package app.small.airlive

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min

/*
 * 5.2 B4 (E11's buildable part): the Wi-Fi place log. Each time the phone joins a Wi-Fi (a network callback Android keeps
 * while Air Live is closed), every 15 minutes (a JobScheduler job) and each minute while TRAILS is open, Air Live notes which
 * of your named places the connected access point belongs to. The access point is kept only as a 6-byte SHA-256 code
 * (wifi.csv maps code -> place id, learned while GPS is near a named place); the log itself holds the time and the place id
 * only (filesDir/wifilog.csv, 62 days). Arrivals and leaves become visits; P11 (sleep by place) and T1 (office and home
 * days) read them on days with no trail, and Your places counts their time. Pure here, the Android side in WifiLogAndroid.kt.
 * Wall: with the phone's location off Android hides the access point (02:00:00:00:00:00), and nothing is logged then.
 */

/** One line of the log: at [t] the phone was on the Wi-Fi of place [place] (null = on no known place's Wi-Fi, or none). */
data class WifiSeen(val t: Long, val place: Int?) {
    fun line(): String = "$t,${place ?: "-"}"

    companion object {
        fun parse(s: String): WifiSeen? {
            val p = s.trim().split(',')
            if (p.size < 2) return null
            val t = p[0].toLongOrNull() ?: return null
            if (p[1] == "-") return WifiSeen(t, null)
            return p[1].toIntOrNull()?.let { WifiSeen(t, it) }
        }
    }
}

/** A stay at named place [place] told by its Wi-Fi, from [from] to [to] (epoch ms). */
data class WifiVisit(val place: Int, val from: Long, val to: Long) {
    val minutes: Int get() = ((to - from) / 60_000L).toInt()
}

/** What the Wi-Fi places block on Places tools shows. */
data class WifiLogUi(
    /** The background log's switch; [set] = flipped by you (else it follows the trail's switch). */
    val on: Boolean = false,
    val set: Boolean = false,
    /** Precise location / "Allow all the time" (the background reads need both). */
    val fine: Boolean = false,
    val bg: Boolean = false,
    /** Wi-Fi access points tied to a named place. */
    val known: Int = 0,
    /** Arrivals at a named place by its Wi-Fi in the last 7 days. */
    val arrivals: Int = 0,
    /** Days of the last 60 with no trail that the Wi-Fi placed, and the minutes it placed on them. */
    val days: Int = 0,
    val minutes: Int = 0,
    /** The newest line (null = none yet). */
    val lastAt: Long? = null,
)

object WifiMath {
    /** Days the log keeps. */
    const val KEEP_DAYS = 62L
    /** Two sightings of the same place this close (with nothing else between) are one stay: bridges Android's night pauses. */
    const val JOIN_MS = 6 * 3_600_000L
    /** A stay runs on past its last sighting by half the gap to the next line, at most this long. */
    const val TAIL_MS = 8 * 60_000L
    /** The same value is written again at most this often (a change is written at once). */
    const val SAME_EVERY_MS = 10 * 60_000L
    /** P11: a night began at the place of a stay that holds its start or ended this long before it. */
    const val BEFORE_MS = 3 * 3_600_000L
    /** Learning in the background: a trail point this fresh, within [PlaceMath.R] of a named place, ties the Wi-Fi to it. */
    const val FRESH_FIX_MS = 10 * 60_000L
    /** ... and good to this many metres. */
    const val LEARN_ACC = 100f
    /** Android's hidden access point (location off, or no location permission). */
    const val HIDDEN = "02:00:00:00:00:00"
    private const val DAY_MS = 86_400_000L

    /** The access point's code: the first 6 bytes of its SHA-256 (the address itself is never kept). */
    fun hash(bssid: String): String = MessageDigest.getInstance("SHA-256").digest(bssid.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    /** wifi.csv: "code,place id" lines. */
    fun parseMap(lines: List<String>): Map<String, Int> = lines.mapNotNull { l -> l.split(',').takeIf { it.size == 2 }?.let { p -> p[1].trim().toIntOrNull()?.let { p[0].trim() to it } } }.toMap()
    fun mapText(m: Map<String, Int>): String = m.entries.joinToString("") { "${it.key},${it.value}\n" }

    /**
     * What one look at the connected Wi-Fi means: null = nothing to write (the address is hidden, so where the phone is cannot
     * be told), else the line ([WifiSeen.place] null = no Wi-Fi, or one that belongs to no named place).
     */
    fun seen(t: Long, bssid: String?, map: Map<String, Int>, named: List<Place>): WifiSeen? {
        if (bssid == HIDDEN) return null
        if (bssid.isNullOrBlank()) return WifiSeen(t, null)
        val id = map[hash(bssid)]?.takeIf { pid -> named.any { it.id == pid } }
        return WifiSeen(t, id)
    }

    /** Whether to add [e] after the log's last line [last]: a change, or the same value [SAME_EVERY_MS] later. */
    fun worth(last: WifiSeen?, e: WifiSeen): Boolean = last == null || last.place != e.place || e.t - last.t >= SAME_EVERY_MS || e.t < last.t

    /** The log's lines of the last [KEEP_DAYS] days, in time order. */
    fun kept(log: List<WifiSeen>, now: Long): List<WifiSeen> = log.filter { it.t >= now - KEEP_DAYS * DAY_MS }.sortedBy { it.t }

    /** True once the oldest line is a day past [KEEP_DAYS]: the file is rewritten then (else a new line is appended). */
    fun stale(log: List<WifiSeen>, now: Long): Boolean = log.isNotEmpty() && log.minOf { it.t } < now - (KEEP_DAYS + 1) * DAY_MS

    /**
     * Learning: the connected access point is tied to the named place within [PlaceMath.R] of [fix] when the fix is no older
     * than [FRESH_FIX_MS] and good to [LEARN_ACC]. The new map, or null when nothing changes.
     */
    fun learn(map: Map<String, Int>, bssid: String?, fix: Pt?, named: List<Place>, now: Long): Map<String, Int>? {
        if (bssid.isNullOrBlank() || bssid == HIDDEN || fix == null) return null
        if (now - fix.t > FRESH_FIX_MS || fix.t > now + 60_000L || fix.acc > LEARN_ACC) return null
        val here = PlaceMath.near(fix.lat, fix.lon, named) ?: return null
        val h = hash(bssid)
        return if (map[h] == here.id) null else map + (h to here.id)
    }

    /**
     * Stays from the log: a sighting of a place opens one, more sightings of the same place within [JOIN_MS] extend it, and
     * the next other line closes it. The end is the last sighting plus half the gap to that line (at most [TAIL_MS]); the
     * last stay of the log ends at most [TAIL_MS] after its last sighting, and never after [now].
     */
    fun visits(log: List<WifiSeen>, now: Long): List<WifiVisit> {
        val out = ArrayList<WifiVisit>()
        var cur: Int? = null
        var from = 0L
        var last = 0L
        fun close(next: Long?) {
            val p = cur ?: return
            val tail = if (next == null) TAIL_MS else min(TAIL_MS, (next - last) / 2)
            out += WifiVisit(p, from, max(from, min(last + tail, max(now, last))))
            cur = null
        }
        for (e in log.sortedBy { it.t }) {
            if (cur != null && e.place == cur && e.t - last <= JOIN_MS) { last = e.t; continue }
            close(e.t)
            if (e.place != null) { cur = e.place; from = e.t; last = e.t }
        }
        close(null)
        return out
    }

    /** The day's stays at the named places' centres from [visits], cut to the day (a place no longer named is left out). */
    fun stays(visits: List<WifiVisit>, named: List<Place>, date: LocalDate, zone: ZoneId): List<Stay> {
        val s0 = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val s1 = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return visits.mapNotNull { v ->
            val p = named.firstOrNull { it.id == v.place } ?: return@mapNotNull null
            val f = max(v.from, s0)
            val t = min(v.to, s1)
            if (t <= f) null else Stay(p.lat, p.lon, f, t)
        }
    }

    /** P11: the place at [t]: the stay that holds it, else the newest one that ended within [BEFORE_MS] before it. */
    fun at(visits: List<WifiVisit>, t: Long): Int? =
        visits.firstOrNull { t in it.from..it.to }?.place
            ?: visits.filter { it.to <= t && t - it.to <= BEFORE_MS }.maxByOrNull { it.to }?.place

    /** Arrivals at a named place since [from] (each stay's start). */
    fun arrivals(visits: List<WifiVisit>, from: Long): Int = visits.count { it.from >= from }

    /** The log without the lines of the days [from]..[to] (in [zone]). */
    fun without(log: List<WifiSeen>, from: LocalDate, to: LocalDate, zone: ZoneId): List<WifiSeen> {
        val a = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val b = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return log.filter { it.t < a || it.t >= b }
    }

    /** A forgotten place's lines become "no known place" (its number may go to a place named later). */
    fun forget(log: List<WifiSeen>, id: Int): List<WifiSeen> = log.map { if (it.place == id) it.copy(place = null) else it }

    /** The dates the log has lines for (in [zone]). */
    fun dates(log: List<WifiSeen>, zone: ZoneId): Set<LocalDate> = log.map { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.toSet()
}
