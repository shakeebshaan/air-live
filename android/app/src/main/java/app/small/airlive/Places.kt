package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * Air Live 3.2 "Places": every day's trail recorded by itself (D26) and what the trails tell over weeks (D5-D25).
 * Pure functions on fixes, activity changes and the band's minutes, so they are tested off the phone. Nothing here
 * guesses a line between fixes it does not have: poor fixes and jumps are dropped, gaps stay gaps.
 */

/** D26: on or off, and paused until (epoch ms). 5.1 A1: on by default (a fresh install keeps the day's places from the start). */
data class TrailCfg(val on: Boolean = true, val pausedUntil: Long = 0, val autoWorkouts: Boolean = true) {
    fun line() = "${if (on) 1 else 0},$pausedUntil,${if (autoWorkouts) 1 else 0}"

    companion object {
        fun parse(s: String?): TrailCfg {
            val p = s?.split(',') ?: return TrailCfg()
            return TrailCfg(p[0] == "1", p.getOrNull(1)?.toLongOrNull() ?: 0, p.getOrNull(2) != "0")
        }

        /**
         * 5.1 A1, once per install: a stored "off" (the old default) is switched on, and the flag is set so a trail switched
         * off after 5.1 stays off. Returns the settings to store (null = leave them) and the flag to keep.
         */
        fun migrate51(stored: String?, flagged: Boolean): Pair<TrailCfg?, Boolean> {
            if (flagged) return null to true
            val c = stored?.let { parse(it) } ?: return null to true
            return (if (!c.on) c.copy(on = true) else null) to true
        }
    }
}

/** D26: a stretch of a day's trail in one way of moving: points [from]..[to] of the day's fixes. */
data class Leg(val from: Int, val to: Int, val mode: Doing, val metres: Double, val secs: Long, val start: Long, val end: Long)

/** D26: where the phone stayed between two legs (5 minutes or more). */
data class Stop(val lat: Double, val lon: Double, val from: Long, val to: Long) {
    val minutes: Int get() = ((to - from) / 60_000).toInt()
}

data class DayTrail(
    val date: LocalDate, val pts: List<Pt>, val legs: List<Leg>, val stops: List<Stop>, val km: Map<Doing, Double>,
    val movingS: Long, val liveHr: Int, val syncedHr: Int, val dropped: Int,
    /** 5.1 A2: the day's still fixes (low-power, while still), never joined into the moving line; they place the stays. */
    val stayPts: List<Pt> = emptyList(),
) {
    val totalKm: Double get() = km.values.sum()

    /** 6.0 C-71: the day's km on foot and by bike (a drive is not a day trail's distance). */
    val movedKm: Double get() = km.filterKeys { it != Doing.VEHICLE }.values.sum()
    fun legPts(l: Leg): List<Pt> = pts.subList(l.from, l.to + 1)
}

/** Round 4 C-100: the one GPS service of a walk. */
enum class TrailGps { TRAIL, RECORDING }

object TrailMath {
    const val MAX_ACC = 20f
    const val GAP_MS = 3 * 60_000L
    const val STOP_MS = 5 * 60_000L

    /** The GPS interval for a way of moving: faster = more often, so the line keeps its shape (2 to 5 s). */
    fun intervalMs(d: Doing?): Long = when (d) {
        Doing.BIKE -> 2_000
        Doing.RUN -> 3_000
        else -> 5_000
    }

    /** 5.1.2 part 2: the screen off on Android 12+: the trail's fixes are handed over a minute at a time (0 = one by one). */
    fun batchMs(screenOn: Boolean, sdk: Int): Long = if (!screenOn && sdk >= 31) 60_000L else 0L

    /** 5.1.2 part 2: a fix's own time (GPS time), or the arrival time when the fix has none or one far off. */
    fun fixTime(fix: Long, now: Long): Long = if (fix > 0 && fix <= now + 60_000L && fix >= now - 10 * 60_000L) fix else now

    /** Fastest believable speed between two kept fixes (m/s): a jump faster than this is a bad fix, not a move. */
    fun maxSpeed(d: Doing?): Double = when (d) {
        Doing.VEHICLE -> 70.0
        Doing.BIKE -> 25.0
        null -> 70.0
        else -> 12.0
    }

    /** Keep a fix: accurate to 20 m or better, not before the last, and no jump faster than the way of moving allows. */
    fun keep(last: Pt?, p: Pt, mode: Doing?): Boolean {
        if (p.acc > MAX_ACC) return false
        if (last == null) return true
        if (p.t <= last.t) return false
        val d = TrackMath.dist(last, p)
        val dt = (p.t - last.t) / 1000.0
        // after a long gap any place is believable: the trail breaks there anyway
        if (p.t - last.t > GAP_MS) return true
        return d / dt <= maxSpeed(mode) + 3.0
    }

    fun modeAt(marks: List<DoingMark>, t: Long): Doing? = marks.lastOrNull { it.t <= t }?.what

    /**
     * Round 4 C-100 (under 1 % of their battery an hour): who runs the walk's GPS. A recording running owns it, and the day's
     * trail draws from its fixes; else the trail runs its own. Never both: two services, two notifications and two GPS
     * and pressure listeners for one walk (DoingReceiver starts both from one activity change).
     */
    fun gpsOwner(recording: Boolean): TrailGps = if (recording) TrailGps.RECORDING else TrailGps.TRAIL

    /** Round 4 C-100: a recording's fix drawn on the trail: kept as the trail keeps its own, no closer than its walk pace (5 s). */
    fun feedKeep(last: Pt?, p: Pt): Boolean = keep(last, p, null) && (last == null || p.t - last.t >= intervalMs(Doing.WALK))

    /** Round 4 C-100: after a recording, the trail takes GPS back only when the last change is a move of the last 30 minutes. */
    fun resumeAfterRecording(last: DoingMark, now: Long): Boolean = last.what != Doing.STILL && now - last.t <= 30 * 60_000L

    /** A rough way of moving from speed alone, only where activity recognition said nothing. */
    fun guess(mps: Double): Doing = when {
        mps < 2.3 -> Doing.WALK
        mps < 4.6 -> Doing.RUN
        mps < 9.0 -> Doing.BIKE
        else -> Doing.VEHICLE
    }

    fun clean(pts: List<Pt>, marks: List<DoingMark>): Pair<List<Pt>, Int> {
        val out = ArrayList<Pt>(pts.size)
        var dropped = 0
        for (p in pts.sortedBy { it.t }) {
            if (keep(out.lastOrNull(), p, modeAt(marks, p.t)?.takeIf { it != Doing.STILL })) out += p else dropped++
        }
        return out to dropped
    }

    /**
     * Legs: broken at gaps over 3 minutes and where activity recognition saw a change of way. Round 7 C-173: a leg's metres
     * by the recording's own rule (TrackMath.anchors: a fix counts once it is 4 m, or 80 % of its accuracy, from the last
     * counted one, a glitch left out), so the GPS jitter of a stop, and the 2 to 5 minutes the trail runs on after one, add
     * nothing, and "That day" agrees with Workouts' "by GPS" for the same walk.
     */
    fun legs(pts: List<Pt>, marks: List<DoingMark>): List<Leg> {
        if (pts.size < 2) return emptyList()
        val out = ArrayList<Leg>()
        var a = 0
        fun close(b: Int) {
            if (b - a < 1) return
            val m = TrackMath.anchors(pts.subList(a, b + 1)).lastOrNull()?.d ?: 0.0
            val secs = (pts[b].t - pts[a].t) / 1000
            val said = modeAt(marks, pts[a].t + (pts[b].t - pts[a].t) / 2)?.takeIf { it != Doing.STILL }
            val mode = said ?: guess(if (secs > 0) m / secs else 0.0)
            out += Leg(a, b, mode, m, secs, pts[a].t, pts[b].t)
        }
        for (i in 1 until pts.size) {
            val gap = pts[i].t - pts[i - 1].t > GAP_MS
            val change = marks.any { it.t > pts[i - 1].t && it.t <= pts[i].t && it.what != Doing.STILL && it.what != modeAt(marks, pts[i - 1].t) }
            if (gap) { close(i - 1); a = i } else if (change) { close(i - 1); a = i - 1 }
        }
        close(pts.size - 1)
        return out.filter { it.to > it.from }
    }

    /** Stops: between two legs 5+ minutes apart, at the end of the first (the start of the next when that is 200 m off). */
    fun stops(pts: List<Pt>, legs: List<Leg>): List<Stop> = legs.zipWithNext().mapNotNull { (x, y) ->
        if (y.start - x.end < STOP_MS) return@mapNotNull null
        val p = pts[x.to]
        val q = pts[y.from]
        if (TrackMath.dist(p, q) <= 200) Stop((p.lat + q.lat) / 2, (p.lon + q.lon) / 2, x.end, y.start) else Stop(p.lat, p.lon, x.end, y.start)
    }

    /** The band's synced heart rate for the minutes a fix has no live one (a minute with no reading stays empty). */
    fun fillBpm(pts: List<Pt>, m: Minutes?, dayStart: Long): List<Pt> = if (m == null) pts else pts.map { p ->
        if (p.bpm != null) p else {
            val k = ((p.t - dayStart) / 60_000).toInt()
            val v = m.hr.getOrNull(k)?.takeIf { it > 0 }
            if (v != null) p.copy(bpm = v) else p
        }
    }

    fun day(date: LocalDate, raw: List<Pt>, marks: List<DoingMark>, m: Minutes?, zone: ZoneId, stay: List<Pt> = emptyList()): DayTrail {
        val (kept, dropped) = clean(raw, marks)
        val live = kept.count { it.bpm != null }
        val pts = fillBpm(kept, m, date.atStartOfDay(zone).toInstant().toEpochMilli())
        val legs = legs(pts, marks)
        val km = HashMap<Doing, Double>()
        for (l in legs) km[l.mode] = (km[l.mode] ?: 0.0) + l.metres / 1000
        return DayTrail(date, pts, legs, stops(pts, legs), km, legs.sumOf { it.secs }, live, pts.count { it.bpm != null } - live, dropped, stay.sortedBy { it.t })
    }

    // ------------------------------------------------------------ D17 GPX

    fun gpx(pts: List<Pt>, name: String): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<gpx version="1.1" creator="Air Live" xmlns="http://www.topografix.com/GPX/1/1" xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">""").append('\n')
        sb.append("<trk><name>").append(name.replace("&", "&amp;").replace("<", "&lt;")).append("</name><trkseg>\n")
        var last: Pt? = null
        for (p in pts) {
            if (last != null && p.t - last.t > GAP_MS) sb.append("</trkseg><trkseg>\n")
            sb.append(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\">", p.lat, p.lon))
            p.alt?.let { sb.append(String.format(Locale.US, "<ele>%.1f</ele>", it)) }
            sb.append("<time>").append(Instant.ofEpochMilli(p.t)).append("</time>")
            p.bpm?.let { sb.append("<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>$it</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>") }
            sb.append("</trkpt>\n")
            last = p
        }
        sb.append("</trkseg></trk></gpx>\n")
        return sb.toString()
    }
}

// ---------------------------------------------------------------- D6 places, D7 commute, D23 door-step calm

enum class PlaceKind(val label: String) { HOME("Home"), WORK("Work"), GYM("Gym"), OTHER("Place") }

/** Round 6 C-131: the arrival nudge a stop for stillness at a named place brings (title, text, what a tap opens), if any. */
object Arrival {
    fun nudge(kind: PlaceKind, hour: Int): Triple<String, String, String>? = when {
        kind == PlaceKind.GYM -> Triple("At the gym", "Tap to open Air Live's map and record.", Nudges.OPEN_MAP)
        kind == PlaceKind.HOME && (hour >= 20 || hour < 3) -> Triple("Home for the night", "Tap to start the bedroom check: SLEEP > Phone at night.", Nudges.OPEN_PHONE)
        else -> null
    }

    /** The day's trail is on and not paused (the arrival nudges are the trail's). */
    fun trailOn(cfg: TrailCfg, now: Long): Boolean = cfg.on && now >= cfg.pausedUntil
}

/** A place you named: its centre and kind. Kept in the app's private files. */
data class Place(val id: Int, val lat: Double, val lon: Double, val kind: PlaceKind) {
    fun line() = String.format(Locale.US, "%d,%.5f,%.5f,%s", id, lat, lon, kind.name)
    val name: String get() = if (kind == PlaceKind.OTHER) "Place $id" else kind.label

    companion object {
        fun parse(s: String): Place? {
            val p = s.trim().split(',')
            if (p.size < 4) return null
            return try {
                Place(p[0].toInt(), p[1].toDouble(), p[2].toDouble(), PlaceKind.valueOf(p[3]))
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** Where the phone stayed (from [from] to [to], epoch ms). */
data class Stay(val lat: Double, val lon: Double, val from: Long, val to: Long) {
    val minutes: Int get() = ((to - from) / 60_000).toInt()
}

/** D6: one place found from the stays: time there, visits, the band's heart rate and steps while there. */
data class PlaceSum(
    val lat: Double, val lon: Double, val place: Place?, val minutes: Int, val visits: Int, val nightMin: Int, val workMin: Int,
    val avgHr: Int?, val stepsPerH: Int?, val guess: PlaceKind?, val calmMin: Double? = null,
)

data class Commute(val date: LocalDate, val leave: Long, val arrive: Long, val toWork: Boolean, val hr: Int?) {
    val minutes: Int get() = ((arrive - leave) / 60_000).toInt()
}

object PlaceMath {
    const val R = 150.0

    /**
     * The stays of a day: before the first leg, between legs (stops) and after the last, up to [upto]; 5.1 A2: merged with
     * the day's still fixes ([StayMath.merge]), so a still day has its places too.
     */
    fun stays(d: DayTrail, zone: ZoneId, upto: Long): List<Stay> {
        val s0 = d.date.atStartOfDay(zone).toInstant().toEpochMilli()
        val s1 = min(upto, d.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        val legStays = legStays(d, s0, s1)
        if (d.stayPts.isEmpty()) return legStays
        return StayMath.merge(legStays, d.legs.map { it.start..it.end }, d.stayPts, s0, s1)
    }

    /** The stays the legs alone give (before the first, between, after the last). */
    private fun legStays(d: DayTrail, s0: Long, s1: Long): List<Stay> {
        if (d.legs.isEmpty()) return emptyList()
        val out = ArrayList<Stay>()
        val f = d.pts[d.legs.first().from]
        if (d.legs.first().start - s0 >= TrailMath.STOP_MS) out += Stay(f.lat, f.lon, s0, d.legs.first().start)
        d.stops.forEach { out += Stay(it.lat, it.lon, it.from, it.to) }
        val l = d.pts[d.legs.last().to]
        if (s1 - d.legs.last().end >= TrailMath.STOP_MS) out += Stay(l.lat, l.lon, d.legs.last().end, s1)
        return out
    }

    fun near(lat: Double, lon: Double, places: List<Place>, r: Double = R): Place? =
        places.map { it to TrackMath.dist(lat, lon, it.lat, it.lon) }.filter { it.second <= r }.minByOrNull { it.second }?.first

    /**
     * D6: stays grouped by place (within 150 m of a group's first stay, longest first). Home is guessed as the group
     * with the most time between midnight and 5:00, work as the one (not home) with the most weekday 9:00-17:00 time on
     * 3+ days. The band's heart rate and steps while there come from its synced minutes ([hrAt], [stepsAt]).
     */
    fun places(stays: List<Stay>, named: List<Place>, zone: ZoneId, hrAt: (Long) -> Int?, stepsAt: (Long) -> Int?): List<PlaceSum> {
        class G(val lat: Double, val lon: Double, val place: Place?) { val stays = ArrayList<Stay>() }
        val groups = ArrayList<G>()
        named.forEach { groups += G(it.lat, it.lon, it) }
        for (s in stays.sortedByDescending { it.minutes }) {
            val g = groups.firstOrNull { TrackMath.dist(it.lat, it.lon, s.lat, s.lon) <= R } ?: G(s.lat, s.lon, null).also { groups += it }
            g.stays += s
        }
        fun overlap(s: Stay, test: (java.time.ZonedDateTime) -> Boolean): Int {
            var n = 0
            var t = s.from
            while (t < s.to) {
                if (test(Instant.ofEpochMilli(t).atZone(zone))) n++
                t += 60_000
            }
            return n
        }
        val sums = groups.filter { it.stays.isNotEmpty() || it.place != null }.map { g ->
            var hrSum = 0L
            var hrN = 0
            var steps = 0L
            var stepN = 0
            for (s in g.stays) {
                var t = s.from
                while (t < s.to) {
                    hrAt(t)?.let { if (it > 0) { hrSum += it; hrN++ } }
                    stepsAt(t)?.let { steps += it; stepN++ }
                    t += 60_000
                }
            }
            val night = g.stays.sumOf { s -> overlap(s) { it.hour < 5 } }
            val work = g.stays.sumOf { s -> overlap(s) { it.dayOfWeek.value <= 5 && it.hour in 9 until 17 } }
            PlaceSum(
                g.lat, g.lon, g.place, g.stays.sumOf { it.minutes }, g.stays.size, night, work,
                if (hrN >= 10) (hrSum / hrN).toInt() else null, if (stepN >= 30) (steps * 60 / stepN).toInt() else null, null,
            )
        }.sortedByDescending { it.minutes }
        val home = sums.filter { it.nightMin >= 60 }.maxByOrNull { it.nightMin }
        val workDays = { p: PlaceSum ->
            groups.firstOrNull { it.lat == p.lat && it.lon == p.lon }?.stays?.filter { s -> Instant.ofEpochMilli(s.from).atZone(zone).dayOfWeek.value <= 5 }
                ?.map { Instant.ofEpochMilli(it.from).atZone(zone).toLocalDate() }?.toSet()?.size ?: 0
        }
        val work = sums.filter { it !== home && it.workMin >= 120 && workDays(it) >= 3 }.maxByOrNull { it.workMin }
        return sums.map { s -> if (s.place == null) s.copy(guess = if (s === home) PlaceKind.HOME else if (s === work) PlaceKind.WORK else null) else s }
    }

    /** D7: each move from home to work or back on a day: door to door, with the heart rate on the way. */
    fun commutes(days: List<DayTrail>, places: List<Place>, zone: ZoneId, now: Long): List<Commute> {
        val home = places.firstOrNull { it.kind == PlaceKind.HOME } ?: return emptyList()
        val work = places.firstOrNull { it.kind == PlaceKind.WORK } ?: return emptyList()
        val out = ArrayList<Commute>()
        for (d in days) {
            val st = stays(d, zone, now).map { it to near(it.lat, it.lon, listOf(home, work)) }
            for ((a, b) in st.zipWithNext()) {
                val pa = a.second ?: continue
                val pb = b.second ?: continue
                if (pa == pb) continue
                val way = d.pts.filter { it.t in a.first.to..b.first.from }
                val bpm = way.mapNotNull { it.bpm }
                out += Commute(d.date, a.first.to, b.first.from, pb.kind == PlaceKind.WORK, if (bpm.size >= 10) bpm.average().roundToInt() else null)
            }
        }
        return out
    }

    /**
     * D23: minutes after arriving until the band's heart rate settles: 3 minutes in a row at or under [rest] + 10, within
     * an hour. Null when it never does or the minutes are missing.
     */
    fun settle(arrive: Long, rest: Int, hrAt: (Long) -> Int?): Int? {
        var run = 0
        var seen = 0
        for (k in 0 until 60) {
            val v = hrAt(arrive + k * 60_000L)?.takeIf { it > 0 }
            if (v == null) { run = 0; continue }
            seen++
            if (v <= rest + 10) run++ else run = 0
            if (run == 3) return k - 2
        }
        return null
    }
}

// ---------------------------------------------------------------- D5 heart map, D20 fog of war

data class HeatCell(val lat: Double, val lon: Double, val bpm: Double, val n: Int)

object Grid {
    /** A cell id of about [m] metres around ([lat], [lon]). */
    fun cell(lat: Double, lon: Double, m: Double): Long {
        val dy = m / 111_320.0
        val dx = m / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        val y = floor(lat / dy).toLong()
        val x = floor(lon / dx).toLong()
        return (y shl 32) xor (x and 0xFFFFFFFFL)
    }

    /** D5: the band's heart rate per 200 m cell (trail fixes and the minutes at the stays), 10+ readings a cell. */
    fun heat(pts: List<Pt>, stays: List<Stay>, hrAt: (Long) -> Int?, m: Double = 200.0): List<HeatCell> {
        class A { var lat = 0.0; var lon = 0.0; var sum = 0.0; var n = 0 }
        val map = HashMap<Long, A>()
        fun add(lat: Double, lon: Double, bpm: Int) {
            val a = map.getOrPut(cell(lat, lon, m)) { A() }
            a.lat += lat; a.lon += lon; a.sum += bpm; a.n++
        }
        // one fix a minute at most per cell from the trail, so a slow walk does not outweigh the rest
        var lastT = Long.MIN_VALUE / 2
        for (p in pts) { val b = p.bpm ?: continue; if (p.t - lastT >= 60_000) { add(p.lat, p.lon, b); lastT = p.t } }
        for (s in stays) {
            var t = s.from
            while (t < s.to) { hrAt(t)?.takeIf { it > 0 }?.let { add(s.lat, s.lon, it) }; t += 60_000 }
        }
        return map.values.filter { it.n >= 10 }.map { HeatCell(it.lat / it.n, it.lon / it.n, it.sum / it.n, it.n) }
    }

    /** D20: cells of about 25 m walked within [radius] of a centre, and the share of the area they cover. */
    fun fog(pts: List<Pt>, cLat: Double, cLon: Double, radius: Double = 2_000.0, m: Double = 25.0): Pair<Set<Long>, Double> {
        val lit = HashSet<Long>()
        var last: Pt? = null
        for (p in pts) {
            val l = last
            last = p
            if (TrackMath.dist(cLat, cLon, p.lat, p.lon) > radius) continue
            lit += cell(p.lat, p.lon, m)
            // fill between fixes a few seconds apart so a street lights up whole
            if (l != null && p.t - l.t <= 30_000) {
                val d = TrackMath.dist(l, p)
                val n = (d / (m / 2)).toInt().coerceAtMost(40)
                for (k in 1 until n) { val f = k.toDouble() / n; lit += cell(l.lat + (p.lat - l.lat) * f, l.lon + (p.lon - l.lon) * f, m) }
            }
        }
        val total = PI * radius * radius / (m * m)
        return lit to min(1.0, lit.size / total)
    }
}

// ---------------------------------------------------------------- D8 satellites

data class Sat(val con: Int, val svid: Int, val az: Float, val el: Float, val cn0: Float, val used: Boolean)

object Sky {
    /** GnssStatus constellation types: 1 GPS, 2 SBAS, 3 GLONASS, 4 QZSS, 5 BeiDou, 6 Galileo, 7 NavIC (IRNSS). */
    fun name(con: Int) = when (con) {
        1 -> "GPS"; 2 -> "SBAS"; 3 -> "GLONASS"; 4 -> "QZSS"; 5 -> "BeiDou"; 6 -> "Galileo"; 7 -> "NavIC"; else -> "Other"
    }

    fun counts(sats: List<Sat>): List<Triple<String, Int, Int>> =
        sats.groupBy { it.con }.map { (c, s) -> Triple(name(c), s.size, s.count { it.used }) }.sortedByDescending { it.second }
}

// ---------------------------------------------------------------- D9 workouts that start themselves

object AutoWorkout {
    /** D9: a leg on foot or by bike of 5+ minutes at walking speed or more (1 m/s average) is a workout. */
    fun of(d: DayTrail): List<Leg> = d.legs.filter { passes(it.mode, it.secs, it.metres) }

    /**
     * Round 5 P-81, round 6: THE list of workouts that started themselves: one run, one record, so an auto workout over a band
     * workout ([bandWs]) or a recording ([sessions], [running]) is not listed again. TrailCtl and the shot samples call this.
     */
    fun shown(days: List<DayTrail>, sessions: List<SessionMeta>, running: Long?, bandWs: List<Workout>): List<AutoRun> =
        days.flatMap { d -> of(d).map { l -> d to l } }.filter { (_, l) ->
            !AutoRecMachine.overlaps(sessions, l.start, l.end, running) && bandWs.none { w -> w.start.toEpochMilli() < l.end && w.end.toEpochMilli() > l.start }
        }.map { (d, l) -> val p = d.legPts(l); AutoRun(d.date, l.start, l.end, l.mode, l.metres, p.mapNotNull { it.bpm }.takeIf { it.size >= 5 }?.average()?.toInt(), if (l.mode == Doing.BIKE) null else Height.flatPace(p)) }
            .sortedByDescending { it.start }

    /** D9's rule, also the keep rule of a recording that started by itself (4.15.2 AutoRec: its average speed over its
     *  [movingSecs], so auto-paused stops at crossings do not drag a walk under 1 m/s). */
    fun passes(mode: Doing, secs: Long, metres: Double, movingSecs: Long = secs): Boolean =
        mode in setOf(Doing.WALK, Doing.RUN, Doing.BIKE) && secs >= 300 && movingSecs > 0 && metres / movingSecs >= 1.0
}

// ---------------------------------------------------------------- D12 height, D22 slope-adjusted pace

object Height {
    /** Barometric height (m) from pressure (hPa), standard atmosphere: only its changes are used. */
    fun baro(hpa: Float): Double = 44_330.0 * (1 - (hpa / 1013.25).pow(1 / 5.255))

    /**
     * D12: height along the route (km, m). With the pressure sensor: its changes, set to the GPS height on average
     * (GPS height alone wanders by 10+ m); without: GPS height, median of 5 then averaged over 9.
     */
    fun profile(pts: List<Pt>, hpa: List<Pair<Long, Float>>): List<Pair<Double, Double>> {
        if (pts.size < 2) return emptyList()
        val dist = DoubleArray(pts.size)
        for (i in 1 until pts.size) dist[i] = dist[i - 1] + TrackMath.dist(pts[i - 1], pts[i])
        val baro = baroOf(pts, hpa)
        if (baro.count { it != null } >= pts.size / 2) {
            val both = pts.indices.filter { baro[it] != null && pts[it].alt != null }
            val off = if (both.isNotEmpty()) both.map { pts[it].alt!! - baro[it]!! }.sorted()[both.size / 2] else 0.0
            return pts.indices.filter { baro[it] != null }.map { dist[it] / 1000 to baro[it]!! + off }
        }
        val idx = pts.indices.filter { pts[it].alt != null }
        if (idx.size < 5) return emptyList()
        val raw = idx.map { pts[it].alt!! }
        val med = raw.indices.map { i -> raw.subList(max(0, i - 2), min(raw.size, i + 3)).sorted().let { it[it.size / 2] } }
        val avg = med.indices.map { i -> med.subList(max(0, i - 4), min(med.size, i + 5)).average() }
        return idx.indices.map { dist[idx[it]] / 1000 to avg[it] }
    }

    /** The barometric height at each point (a reading within 30 s), else null. */
    private fun baroOf(pts: List<Pt>, hpa: List<Pair<Long, Float>>): List<Double?> {
        val p = hpa.sortedBy { it.first }
        fun hpaAt(t: Long): Float? {
            if (p.isEmpty()) return null
            var lo = 0
            var hi = p.size - 1
            while (lo < hi) { val mid = (lo + hi) / 2; if (p[mid].first < t) lo = mid + 1 else hi = mid }
            // the nearest reading on either side
            val near = listOfNotNull(p.getOrNull(lo), p.getOrNull(lo - 1)).minByOrNull { abs(it.first - t) } ?: return null
            return near.takeIf { abs(it.first - t) <= 30_000 }?.second
        }
        return pts.map { hpaAt(it.t)?.let(::baro) }
    }

    /** C-17: the barometer covers at least half the route's points (then its climb is used). */
    fun baroCovers(pts: List<Pt>, hpa: List<Pair<Long, Float>>): Boolean =
        pts.size >= 2 && baroOf(pts, hpa).count { it != null } >= pts.size / 2

    /** Metres climbed: a rise counts once it passes 3 m over the last low, so leftover wobble adds nothing. */
    fun climb(prof: List<Pair<Double, Double>>): Double {
        var ref = prof.firstOrNull()?.second ?: return 0.0
        var up = 0.0
        for ((_, h) in prof) {
            if (h > ref + 3) { up += h - ref; ref = h } else if (h < ref - 3) ref = h
        }
        return up
    }

    /**
     * D22: the energy cost of running on a grade (J/kg/m), from the published fit of Minetti and others (2002):
     * 155.4i^5 - 30.4i^4 - 43.3i^3 + 46.3i^2 + 19.5i + 3.6, grade i as a fraction, kept within -45 to +45 %.
     */
    fun cost(i: Double): Double {
        val g = i.coerceIn(-0.45, 0.45)
        return 155.4 * g.pow(5) - 30.4 * g.pow(4) - 43.3 * g.pow(3) + 46.3 * g * g + 19.5 * g + 3.6
    }

    /**
     * D22: pace (s per km) as if flat: each 100 m piece's time divided by its cost against the flat cost. Round 5 P-92: on
     * moving time, as the moving pace beside it (Track.stats' rule: the time between two counted fixes, at most 20 s
     * apart), so on a hilly route the as-if-flat pace is never slower than the real one only because it counted the stops.
     */
    fun flatPace(pts: List<Pt>, prof: List<Pair<Double, Double>> = profile(pts, emptyList())): Double? {
        if (pts.size < 2 || prof.size < 2) return null
        val dist = DoubleArray(pts.size)
        for (i in 1 until pts.size) dist[i] = dist[i - 1] + TrackMath.dist(pts[i - 1], pts[i])
        // moving ms up to each fix: Track's counted fixes (TrackMath.anchors), a gap over 20 s between two of them is a stop
        val mov = LongArray(pts.size)
        val anc = TrackMath.anchors(pts)
        for (k in 1 until anc.size) {
            val dt = anc[k].t - anc[k - 1].t
            val add = if (dt in 1..MOVING_STEP_MS) dt else 0L
            mov[anc[k].i] = mov[anc[k - 1].i] + add
        }
        for (i in 1 until pts.size) if (mov[i] == 0L) mov[i] = mov[i - 1]
        fun altAt(km: Double): Double {
            val j = prof.indexOfFirst { it.first >= km }
            return when {
                j <= 0 -> prof.first().second
                else -> { val (a, b) = prof[j - 1] to prof[j]; if (b.first - a.first < 1e-9) b.second else a.second + (b.second - a.second) * (km - a.first) / (b.first - a.first) }
            }
        }
        var flatSecs = 0.0
        var metres = 0.0
        var i0 = 0
        for (i in 1 until pts.size) {
            if (dist[i] - dist[i0] < 100 && i < pts.size - 1) continue
            val d = dist[i] - dist[i0]
            val dt = (mov[i] - mov[i0]) / 1000.0
            if (d > 20 && dt > 0 && pts[i].t - pts[i0].t < TrailMath.GAP_MS) {
                val grade = (altAt(dist[i] / 1000) - altAt(dist[i0] / 1000)) / d
                flatSecs += dt * cost(0.0) / cost(grade)
                metres += d
            }
            i0 = i
        }
        return if (metres >= 200) flatSecs / metres * 1000 else null
    }

    /** Round 5 P-92: a step between two counted fixes is moving time up to 20 s (Track.stats' rule). */
    const val MOVING_STEP_MS = 20_000L
}

// ---------------------------------------------------------------- D13 daylight

object Sun {
    /**
     * D13: sunrise and sunset (epoch ms) at a place on a date, the NOAA approximation (within a minute or two away from
     * the poles). Null when the sun does not rise or set that day.
     */
    fun times(date: LocalDate, lat: Double, lon: Double, zone: ZoneId): Pair<Long, Long>? {
        val n = date.dayOfYear
        val gamma = 2 * PI / 365 * (n - 1 + 0.5)
        val eqTime = 229.18 * (0.000075 + 0.001868 * cos(gamma) - 0.032077 * sin(gamma) - 0.014615 * cos(2 * gamma) - 0.040849 * sin(2 * gamma))
        val decl = 0.006918 - 0.399912 * cos(gamma) + 0.070257 * sin(gamma) - 0.006758 * cos(2 * gamma) + 0.000907 * sin(2 * gamma) - 0.002697 * cos(3 * gamma) + 0.00148 * sin(3 * gamma)
        val phi = Math.toRadians(lat)
        val c = cos(Math.toRadians(90.833)) / (cos(phi) * cos(decl)) - tan(phi) * tan(decl)
        if (c < -1 || c > 1) return null
        val ha = Math.toDegrees(acos(c))
        val noonUtcMin = 720 - 4 * lon - eqTime
        val mid = date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val rise = mid + ((noonUtcMin - 4 * ha) * 60_000).toLong()
        val set = mid + ((noonUtcMin + 4 * ha) * 60_000).toLong()
        return rise to set
    }

    /** D13: minutes on foot or by bike between sunrise and sunset (outdoors in daylight; a vehicle does not count). */
    fun outdoorMinutes(d: DayTrail, rise: Long, set: Long): Int = d.legs.filter { it.mode != Doing.VEHICLE }.sumOf { l ->
        max(0L, min(l.end, set) - max(l.start, rise)) / 60_000
    }.toInt()
}

// ---------------------------------------------------------------- D14 weather

/** D14: one reading for a place (rounded to about 1 km): temperature, humidity, UV and the air quality index (US AQI). */
data class Wx(val t: Long, val tempC: Double?, val humidity: Double?, val uv: Double?, val aqi: Double?, val tMax: Double?, val rain: Double? = null) {
    /** 4.2 G15: [rain] = rain falling now (mm in the last hour, Open-Meteo's "precipitation"). */
    fun line() = listOf(t, tempC ?: "", humidity ?: "", uv ?: "", aqi ?: "", tMax ?: "", rain ?: "").joinToString(",")

    companion object {
        fun parse(s: String): Wx? {
            val p = s.trim().split(',')
            if (p.size < 6) return null
            return p[0].toLongOrNull()?.let { Wx(it, p[1].toDoubleOrNull(), p[2].toDoubleOrNull(), p[3].toDoubleOrNull(), p[4].toDoubleOrNull(), p[5].toDoubleOrNull(), p.getOrNull(6)?.toDoubleOrNull()) }
        }
    }
}

object Weather {
    /** The place sent to the free service: rounded to 2 decimals (about 1 km). */
    fun round(v: Double) = String.format(Locale.US, "%.2f", v)

    fun url(lat: Double, lon: Double) =
        "https://api.open-meteo.com/v1/forecast?latitude=${round(lat)}&longitude=${round(lon)}&current=temperature_2m,relative_humidity_2m,uv_index,precipitation&daily=temperature_2m_max&forecast_days=1&timezone=auto"

    fun airUrl(lat: Double, lon: Double) =
        "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${round(lat)}&longitude=${round(lon)}&current=us_aqi"

    /** The number after "[key]": inside the block named [block] of a JSON reply (no JSON library needed). */
    fun num(json: String, block: String, key: String): Double? {
        val b = Regex("\"$block\"\\s*:\\s*\\{([^}]*)\\}").find(json)?.groupValues?.get(1) ?: return null
        val v = Regex("\"$key\"\\s*:\\s*\\[?\\s*(-?[0-9.]+)").find(b)?.groupValues?.get(1) ?: return null
        return v.toDoubleOrNull()
    }

    /**
     * 5.2 B5 (T9): the same free forecast service, asked for the last [PressureMath.WX_PAST_H] hours' pressure corrected to
     * the sea (pressure_msl), times in UTC seconds.
     */
    fun pressureUrl(lat: Double, lon: Double) =
        "https://api.open-meteo.com/v1/forecast?latitude=${round(lat)}&longitude=${round(lon)}&hourly=pressure_msl" +
            "&past_hours=${PressureMath.WX_PAST_H}&forecast_hours=1&timeformat=unixtime&timezone=GMT"

    /** 5.2 B5: the hours of a [pressureUrl] reply with a value in range (hours with no value left out). */
    fun pressure(json: String): List<Hpa> {
        val b = Regex("\"hourly\"\\s*:\\s*\\{([^}]*)\\}").find(json)?.groupValues?.get(1) ?: return emptyList()
        val ts = Regex("\"time\"\\s*:\\s*\\[([^\\]]*)\\]").find(b)?.groupValues?.get(1) ?: return emptyList()
        val vs = Regex("\"pressure_msl\"\\s*:\\s*\\[([^\\]]*)\\]").find(b)?.groupValues?.get(1) ?: return emptyList()
        val t = ts.split(',').map { it.trim().toLongOrNull() }
        val v = vs.split(',').map { it.trim().toDoubleOrNull() }
        return t.indices.mapNotNull { k ->
            val a = t[k] ?: return@mapNotNull null
            val h = v.getOrNull(k) ?: return@mapNotNull null
            if (h in PressureMath.VALID) Hpa(a * 1000, h) else null
        }
    }

    fun parse(t: Long, forecast: String?, air: String?): Wx? {
        val w = Wx(
            t, forecast?.let { num(it, "current", "temperature_2m") }, forecast?.let { num(it, "current", "relative_humidity_2m") },
            forecast?.let { num(it, "current", "uv_index") }, air?.let { num(it, "current", "us_aqi") }, forecast?.let { num(it, "daily", "temperature_2m_max") },
            forecast?.let { num(it, "current", "precipitation") },
        )
        return if (w.tempC == null && w.aqi == null) null else w
    }
}

// ---------------------------------------------------------------- D18 ghost, D19 segments, D25 turn-around

object Ghost {
    private fun cum(pts: List<Pt>): DoubleArray {
        val d = DoubleArray(pts.size)
        for (i in 1 until pts.size) d[i] = d[i - 1] + TrackMath.dist(pts[i - 1], pts[i])
        return d
    }

    /** Seconds the old route took to cover [metres] (interpolated); null past its end. */
    fun timeAt(old: List<Pt>, metres: Double): Double? {
        if (old.size < 2) return null
        val d = cum(old)
        if (metres > d.last()) return null
        val j = d.indexOfFirst { it >= metres }.coerceAtLeast(1)
        val f = if (d[j] - d[j - 1] > 1e-9) (metres - d[j - 1]) / (d[j] - d[j - 1]) else 1.0
        return ((old[j - 1].t + (old[j].t - old[j - 1].t) * f) - old[0].t) / 1000.0
    }

    fun bpmAt(old: List<Pt>, metres: Double): Int? {
        val d = cum(old)
        val j = d.indexOfFirst { it >= metres }
        return if (j < 0) null else old.subList(max(0, j - 3), min(old.size, j + 4)).mapNotNull { it.bpm }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    }

    /** D18: seconds ahead of the ghost (negative = behind) and the heart-rate gap at the same spot (now minus then). */
    fun compare(old: List<Pt>, nowMetres: Double, nowSecs: Double, nowBpm: Int?): Pair<Int, Int?>? {
        val then = timeAt(old, nowMetres) ?: return null
        return (then - nowSecs).roundToInt() to bpmAt(old, nowMetres)?.let { b -> nowBpm?.let { it - b } }
    }
}

/** D19: a stretch you repeat: from cell to cell, its length and each pass (start, seconds). */
data class Segment(val aLat: Double, val aLon: Double, val bLat: Double, val bLon: Double, val metres: Double, val passes: List<Pair<Long, Int>>) {
    val best: Int get() = passes.minOf { it.second }
    val last: Pair<Long, Int> get() = passes.maxBy { it.first }
    val newBest: Boolean get() = passes.size >= 2 && last.second == best && passes.count { it.second == best } == 1
}

object Segments {
    private class Hit(val run: Int, val t0: Long, val secs: Int, val metres: Double, val a: Pt, val b: Pt)

    /**
     * D19: points every 50 m along each leg on foot or by bike; a stretch is a pair of 75 m cells passed in that order,
     * 400 m to 3 km apart along the way. Pairs passed in 2+ different legs at a similar length (within 15 %) are
     * segments; the longest that do not share an end with a longer one are kept (5 at most).
     */
    fun find(runs: List<List<Pt>>, cellM: Double = 75.0): List<Segment> {
        val hits = HashMap<Long, ArrayList<Hit>>()
        runs.forEachIndexed { r, pts ->
            if (pts.size < 2) return@forEachIndexed
            val samp = ArrayList<Pair<Pt, Double>>()
            var acc = 0.0
            samp += pts[0] to 0.0
            var lastD = 0.0
            for (i in 1 until pts.size) {
                acc += TrackMath.dist(pts[i - 1], pts[i])
                if (acc - lastD >= 50) { samp += pts[i] to acc; lastD = acc }
            }
            val cells = samp.map { Grid.cell(it.first.lat, it.first.lon, cellM) }
            val seen = HashSet<Long>()
            for (i in samp.indices) for (j in i + 1 until samp.size) {
                val d = samp[j].second - samp[i].second
                if (d < 400) continue
                if (d > 3000) break
                val key = cells[i] * 31 + cells[j]
                if (!seen.add(key)) continue
                hits.getOrPut(key) { ArrayList() } += Hit(r, samp[i].first.t, ((samp[j].first.t - samp[i].first.t) / 1000).toInt(), d, samp[i].first, samp[j].first)
            }
        }
        val cands = hits.values.mapNotNull { hs ->
            if (hs.map { it.run }.toSet().size < 2) return@mapNotNull null
            val med = hs.map { it.metres }.sorted()[hs.size / 2]
            val ok = hs.filter { abs(it.metres - med) <= med * 0.15 && it.secs > 0 }
            if (ok.map { it.run }.toSet().size < 2) null else ok
        }.sortedWith(compareByDescending<List<Hit>> { it.size }.thenByDescending { it.first().metres })
        val out = ArrayList<Segment>()
        for (c in cands) {
            val a = c.first().a
            val b = c.first().b
            if (out.any { TrackMath.dist(it.aLat, it.aLon, a.lat, a.lon) < 300 || TrackMath.dist(it.bLat, it.bLon, b.lat, b.lon) < 300 }) continue
            out += Segment(a.lat, a.lon, b.lat, b.lon, c.map { it.metres }.average(), c.groupBy { it.run }.map { (_, h) -> h.minBy { it.secs }.let { it.t0 to it.secs } })
            if (out.size == 5) break
        }
        return out
    }
}

/** D25: out and back by time (minutes) or distance (metres): the half-way point and the way home. */
data class TurnCfg(val on: Boolean = false, val byTime: Boolean = true, val minutes: Int = 30, val metres: Int = 3_000) {
    fun line() = "${if (on) 1 else 0},${if (byTime) 1 else 0},$minutes,$metres"

    companion object {
        fun parse(s: String?): TurnCfg {
            val p = s?.split(',') ?: return TurnCfg()
            return TurnCfg(p[0] == "1", p.getOrNull(1) != "0", p.getOrNull(2)?.toIntOrNull()?.coerceIn(4, 600) ?: 30, p.getOrNull(3)?.toIntOrNull()?.coerceIn(400, 100_000) ?: 3_000)
        }
    }
}

object Turn {
    fun half(cfg: TurnCfg, secs: Long, metres: Double): Boolean = cfg.on && if (cfg.byTime) secs >= cfg.minutes * 30L else metres >= cfg.metres / 2.0

    /** Compass bearing (degrees) from one point to another. */
    fun bearing(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val p1 = Math.toRadians(aLat)
        val p2 = Math.toRadians(bLat)
        val dl = Math.toRadians(bLon - aLon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** The arrow home, turned against the way you are heading (degrees, 0 = straight on). */
    fun arrow(pts: List<Pt>): Double? {
        if (pts.size < 2) return null
        val here = pts.last()
        val back = pts.lastOrNull { TrackMath.dist(it, here) >= 20 } ?: return null
        val heading = bearing(back.lat, back.lon, here.lat, here.lon)
        val home = bearing(here.lat, here.lon, pts[0].lat, pts[0].lon)
        return ((home - heading) + 360) % 360
    }
}

// ---------------------------------------------------------------- D21 safety check-in

data class SafetyCfg(val on: Boolean = false, val minutes: Int = 10, val number: String = "") {
    fun line() = "${if (on) 1 else 0},$minutes,${number.filter { it.isDigit() || it == '+' }}"

    /** On, with a number a text can go to. */
    val armed: Boolean get() = on && number.count { it.isDigit() } >= 6

    companion object {
        fun parse(s: String?): SafetyCfg {
            val p = s?.split(',') ?: return SafetyCfg()
            return SafetyCfg(p[0] == "1", p.getOrNull(1)?.toIntOrNull()?.coerceIn(2, 120) ?: 10, p.getOrNull(2).orEmpty())
        }
    }
}

object Safety {
    const val COUNTDOWN_S = 60

    enum class Step { NONE, ASK, SEND }

    /**
     * D21 during a recorded outing: not moving for the chosen minutes asks "OK?"; with no answer for 60 s, one text
     * goes to the one number (once per outing). [askedAt] = when the question went up (0 = not asked).
     */
    fun step(cfg: SafetyCfg, recording: Boolean, stillSince: Long?, now: Long, askedAt: Long, sent: Boolean): Step = when {
        !cfg.armed || !recording || sent -> Step.NONE
        askedAt > 0 && now - askedAt >= COUNTDOWN_S * 1000L -> Step.SEND
        askedAt == 0L && stillSince != null && now - stillSince >= cfg.minutes * 60_000L -> Step.ASK
        else -> Step.NONE
    }

    /**
     * The one text: true only when [send] handed it to Android; without the permission, or when it throws, false. [note] tells
     * them what came of it (title, line).
     */
    fun hand(allowed: Boolean, note: (String, String) -> Unit, send: () -> Unit): Boolean {
        if (!allowed) {
            note("Safety text not sent", "Air Live may not send texts: allow SMS for it on the Record a route page, under Safety check-in.")
            return false
        }
        try { send() } catch (e: Exception) {
            note("Safety text failed", "The phone did not take the text (${e.javaClass.simpleName}).")
            return false
        }
        note("Safety text sent", "One text with your last place went to your contact.")
        return true
    }

    fun text(lat: Double?, lon: Double?): String =
        "Air Live safety check: no answer after a stop on a recorded outing." + if (lat != null && lon != null) String.format(Locale.US, " Last place: https://maps.google.com/?q=%.5f,%.5f", lat, lon) else ""
}

/**
 * 6.0.2: D21's state for one recording: which recording, the last place, how long still there, the question, the text.
 * TrailCtl feeds it once a second, also with no recording. Before, this state sat in TrailCtl and outlived a normal
 * recording: the next one asked "OK?" in its first second and texted 60 s later, and after one real text no later recording
 * was watched. The rules:
 * 1. Each recording starts from zero; no recording clears everything.
 * 2. Nothing before this recording's first GPS position taken by this process: points loaded back from the saved track are
 *    older than [born] and do not count.
 * 3. It asks only when GPS itself has shown them in one place for the chosen minutes: from the first position there to the
 *    newest one, not up to now. Lost GPS never asks. No position for more than [LOST_MS]: the user is told, once per recording.
 * 4. GPS back over [MOVED_M] from the last place = the user moved, the clock from zero; nearer, it goes on, and of the time without
 *    a position only [LOST_MS] counts.
 * 5. A question already up runs out normally, with or without GPS.
 * 6. I'm OK: no text, the clock from zero.
 * 7. One text per recording, kept on the phone with the recording's id before it is sent, so a restart never texts twice. A
 *    text Android did not take is not sent: the clock from zero, a later stop asks again.
 * 8. After a restart the clock starts from zero and a question that was up is gone, its notification too: no text without a
 *    question this process showed at least 60 s before. A question the phone did not show is none: no countdown, the clock
 *    from zero.
 * Times run on the phone's own clock (since boot), so setting the time of day never shortens the 60 seconds.
 */
class SafetyRun(private val born: Long, private val out: Out) {
    interface Out {
        /** The line [keep] stored last (null = none). */
        fun kept(): String?
        /** Stores [line]: on disk when this returns. */
        fun keep(line: String)
        /** Shows the question; true = it really is on the phone. */
        fun ask(minutes: Int): Boolean
        /** Sends the one text; true = handed to Android. */
        fun text(number: String): Boolean
        fun waiting()
        /** Takes the question's notification away, if one stands there. */
        fun clear()
    }

    /** When the question went up (0 = none up), and the seconds left to answer it. */
    var askAt = 0L
        private set
    var left = 0
        private set
    /** This recording's one text went. */
    var sent = false
        private set
    private var told = false

    private var rec: Long? = null
    private var began = 0L
    /** The newest position taken: its own time (time of day), and when that was on the phone's clock (null = none yet). */
    private var seen = 0L
    private var fixAt: Long? = null
    /** Its own time again, not moved by a clock set back: nothing up to it is read twice (0 = none yet). */
    private var taken = 0L
    /** Where the still stretch began and since when; a pause moves [since] on, so it only ever grows. */
    private var place: Pt? = null
    private var since = 0L

    init { out.clear() }

    /** One second: [now] on the phone's clock, [wall] the time of day, [recording] the id of the one running (null = none). */
    fun second(now: Long, wall: Long, recording: Long?, cfg: SafetyCfg, track: List<Pt>) {
        if (recording != rec) begin(now, recording)
        if (recording == null) return
        positions(now, wall, track)
        if (!cfg.armed) { ok(now); return }
        val lost = now - (fixAt ?: began) > LOST_MS
        val shown = fixAt.let { it != null && it - since >= cfg.minutes * 60_000L } // rule 3: the positions cover the minutes
        when (Safety.step(cfg, true, since.takeIf { shown }, now, askAt, sent)) {
            Safety.Step.ASK -> if (out.ask(cfg.minutes)) askAt = now else ok(now)
            Safety.Step.SEND -> {
                askAt = 0; sent = true; keep()
                if (!out.text(cfg.number)) { sent = false; keep(); ok(now) }
            }
            // never over a question: both are the same notification
            Safety.Step.NONE -> if (lost && !told && !sent && askAt == 0L) { told = true; keep(); out.waiting() }
        }
        left = if (askAt == 0L) 0 else (Safety.COUNTDOWN_S - ((now - askAt) / 1000).toInt()).coerceAtLeast(0)
    }

    /** I'm OK (and, each second, Safety off or without a number): no question, the clock from zero. */
    fun ok(now: Long) {
        if (askAt != 0L) out.clear()
        askAt = 0; left = 0; since = now
    }

    private fun begin(now: Long, recording: Long?) {
        rec = recording
        began = now
        ok(now)
        seen = max(recording ?: 0L, born)
        fixAt = null
        taken = 0L
        place = null
        val k = recording?.let { r -> out.kept()?.split(',')?.takeIf { it[0] == "$r" } }
        sent = k?.getOrNull(1) == "1"
        told = k?.getOrNull(2) == "1"
    }

    private fun keep() = out.keep("$rec,${if (sent) 1 else 0},${if (told) 1 else 0}")

    /** The positions that came since the last second, oldest first (with the screen off up to 2 minutes of them at once). */
    private fun positions(now: Long, wall: Long, track: List<Pt>) {
        // the time of day was set back: the next position's time is before those taken (or loaded), which stay taken
        if (seen > wall) { seen = wall; if (taken == 0L) taken = track.lastOrNull()?.t ?: 0L }
        var i = track.size
        while (i > 0 && track[i - 1].t > seen && track[i - 1].t != taken) i--
        while (i < track.size) {
            val p = track[i++]
            seen = p.t
            taken = p.t
            val last = fixAt
            val at = max(now - max(0L, wall - p.t), last ?: Long.MIN_VALUE)
            // rule 4: a longer gap counts for LOST_MS only; never back (an I'm OK may be newer than a batch's positions)
            if (last != null) since += max(0L, at - max(last + LOST_MS, since))
            if (place.let { it == null || TrackMath.dist(it, p) > MOVED_M }) { place = p; since = max(since, at) }
            fixAt = at
        }
    }

    companion object {
        /**
         * No position for longer than this = GPS lost. With the screen off Android hands positions over every 2 minutes, so
         * 2 minutes without one is normal.
         */
        const val LOST_MS = 180_000L
        const val MOVED_M = 25.0
    }
}

/** A date's file name and back. */
internal fun dayKey(d: LocalDate) = d.toString()
internal val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
internal fun pearson(xs: List<Double>, ys: List<Double>): Double? {
    if (xs.size < 5 || xs.size != ys.size) return null
    val mx = xs.average()
    val my = ys.average()
    var sxy = 0.0
    var sxx = 0.0
    var syy = 0.0
    for (i in xs.indices) { sxy += (xs[i] - mx) * (ys[i] - my); sxx += (xs[i] - mx).pow(2); syy += (ys[i] - my).pow(2) }
    return if (sxx <= 0 || syy <= 0) null else sxy / sqrt(sxx * syy)
}
