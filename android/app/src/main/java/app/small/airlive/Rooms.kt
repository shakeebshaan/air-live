package app.small.airlive

import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Air Live 5.1 C (rooms at home). Android gives no room location; the only free route is a Wi-Fi fingerprint: the signal
 * strengths of every access point the phone hears (the home router and the neighbours'), taught per room, measured by
 * leave-one-out on the taught scans and shown only where it is good (70 % or better overall). It says where the PHONE is:
 * a phone left on a table stays in that room. Pure parts here (tested off the phone); the scans are in RoomsAndroid.kt.
 * No access point is ever stored or shown by its BSSID: each is hashed with an install salt first.
 */

/** One room segment of a day: where the phone was (a Wi-Fi guess) from [from] to [to] (epoch ms). */
data class RoomSeg(val room: String, val from: Long, val to: Long)

/** A taught room (or rooms shown joined) and how well its own teach scans are told apart (leave-one-out). */
data class RoomSum(val name: String, val scans: Int, val teaches: Int, val right: Int, val of: Int)

/** Wi-Fi RTT (exact ranging to access points that answer it): what this phone and these access points allow. */
enum class RoomRtt { NONE, NO_AP, NO_PERM, USED }

/** What the ROOMS parts show. */
data class RoomsUi(
    val on: Boolean = true,
    val rooms: List<RoomSum> = emptyList(),
    /** Leave-one-out over every teach scan: right, of (null before two rooms are taught). */
    val overall: Pair<Int, Int>? = null,
    /** Rooms Wi-Fi cannot tell apart, shown joined ("Kitchen / Hall"). */
    val merged: List<List<String>> = emptyList(),
    /** At home now: the room (null = just Home, or not at home, or rooms off / under 70 %). */
    val now: String? = null,
    val atHome: Boolean = false,
    /** A teach running: the room's name, seconds left, scans so far. */
    val teaching: String? = null,
    val teachLeft: Int = 0,
    val teachScans: Int = 0,
    /** The rooms of each day shown on TRAILS (the period's days). */
    val segs: Map<LocalDate, List<RoomSeg>> = emptyMap(),
    /** The taught room names in the order they were first taught (their colours follow this order). */
    val names: List<String> = emptyList(),
    /** Wi-Fi RTT on this phone here. */
    val rtt: RoomRtt = RoomRtt.NONE,
    /** Location is missing or off, so Android hands out no scan results. */
    val noScans: Boolean = false,
    /** The last teach ended with no scan at all (throttled, Wi-Fi scanning off). */
    val teachFailed: Boolean = false,
) {
    /** The gate: rooms show only at 70 % or better overall. */
    val good: Boolean get() = overall?.let { (r, n) -> n > 0 && r * 100 >= 70 * n } == true

    /** The label a taught room shows under (its joined group when merged). */
    fun labelOf(room: String): String = merged.firstOrNull { room in it }?.joinToString(" / ") ?: room

    /** The rooms as they show, joined groups once, in teach order (the strip's and the bars' colour order). */
    val labels: List<String> get() = names.map { labelOf(it) }.distinct()
}

sealed interface RoomCmd {
    data class Teach(val name: String) : RoomCmd
    data object StopTeach : RoomCmd
    data class Delete(val name: String) : RoomCmd
    data object DeleteAll : RoomCmd
    data class On(val on: Boolean) : RoomCmd
}

/**
 * One Wi-Fi scan: when, the room it was taught in (empty for a scan to guess), the teach it belongs to (1, 2 ...), the
 * hashed access points with their signal (dBm) and, where the phone and an access point allow it, RTT distances in
 * decimetres (hashed ids too).
 */
data class RoomScan(val t: Long, val room: String, val teach: Int, val ap: Map<String, Int>, val rtt: Map<String, Int> = emptyMap()) {
    /** One line of rooms/scans.csv: t|room|teach|id:rssi,...|id:dm,... (ids are hashes, never a BSSID). */
    fun line(): String = "$t|${RoomMath.clean(room)}|$teach|" + ap.entries.joinToString(",") { "${it.key}:${it.value}" } + "|" + rtt.entries.joinToString(",") { "${it.key}:${it.value}" }

    companion object {
        fun parse(s: String): RoomScan? {
            val p = s.trim().split('|')
            if (p.size < 4) return null
            fun kv(x: String): Map<String, Int> = if (x.isBlank()) emptyMap() else x.split(',').mapNotNull { e ->
                val i = e.lastIndexOf(':'); if (i <= 0) null else e.substring(i + 1).toIntOrNull()?.let { e.substring(0, i) to it }
            }.toMap()
            return try { RoomScan(p[0].toLong(), p[1], p[2].toInt(), kv(p[3]), kv(p.getOrElse(4) { "" })) } catch (_: NumberFormatException) { null }
        }
    }
}

/** A room guess: the room, how far ahead of the next room it is ([margin], dB), and that next room. */
data class RoomGuess(val room: String, val margin: Double, val second: String?)

/** Leave-one-out over the taught scans: per label (right, of), overall, confusions (true label -> guessed label) and the margins. */
class RoomLoo(val per: Map<String, Pair<Int, Int>>, val right: Int, val of: Int, val confused: Map<Pair<String, String>, Int>, val margins: List<Pair<Double, Boolean>>)

/** The model the guesses use: the joined groups, each room's label, the leave-one-out run and the margin threshold. */
class RoomModel(val groups: List<List<String>>, val label: Map<String, String>, val loo: RoomLoo, val threshold: Double) {
    val good: Boolean get() = groups.size >= 2 && loo.of > 0 && loo.right * 100 >= 70 * loo.of
}

object RoomMath {
    /** A missing access point counts as this weak (dBm). */
    const val MISSING = -100
    /** k of kNN: per room the mean distance of its nearest k taught scans. */
    const val K = 3
    /** A pair confused in more than this share of their scans is shown joined. */
    const val MERGE = 0.30
    /** RTT: about 3 dB per metre (distances are kept in decimetres). */
    const val DB_PER_M = 3.0
    /** A guess stands this long in a day's segments unless the next one comes sooner. */
    const val STANDS_MS = 20 * 60_000L
    /** The names the teach page offers (typed names are allowed too). */
    val NAMES = listOf("Bedroom", "Kitchen", "Hall", "Office", "Bathroom", "Balcony")

    /** An access point's id: SHA-256 of the install salt and the BSSID, 16 hex characters. The BSSID itself is never kept. */
    fun hash(salt: String, bssid: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + bssid.lowercase(Locale.US)).toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    /** A room name fit for the files (no separators, trimmed, at most 24 characters). */
    fun clean(name: String): String = name.replace(Regex("[|,:;\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().take(24)

    /** Euclidean distance over every access point either scan heard (a missing one = [MISSING]), plus RTT where both have it. */
    fun dist(a: RoomScan, b: RoomScan): Double {
        var s = 0.0
        for ((k, v) in a.ap) { val w = b.ap[k] ?: MISSING; s += (v - w).toDouble().let { it * it } }
        for ((k, w) in b.ap) if (k !in a.ap) s += (MISSING - w).toDouble().let { it * it }
        for ((k, v) in a.rtt) { val w = b.rtt[k] ?: continue; val d = (v - w) / 10.0 * DB_PER_M; s += d * d }
        return sqrt(s)
    }

    /**
     * kNN: per label (the room, or its joined group via [labelOf]) the mean distance of its nearest min([K], n) scans in
     * [model]; the guess is the nearest label, its margin the next label's distance minus its own. Null with fewer than two
     * labels (nothing to tell apart) or an empty scan.
     */
    fun guess(scan: RoomScan, model: List<RoomScan>, labelOf: (String) -> String = { it }): RoomGuess? {
        if (scan.ap.isEmpty()) return null
        val by = model.groupBy { labelOf(it.room) }
        if (by.size < 2) return null
        val score = by.mapValues { (_, ss) -> ss.map { dist(scan, it) }.sorted().take(min(K, ss.size)).average() }
        val order = score.entries.sortedBy { it.value }
        return RoomGuess(order[0].key, order[1].value - order[0].value, order[1].key)
    }

    /**
     * Leave-one-out: each taught scan is guessed from the others with its own teach left out (the whole 60 s walk it came
     * from, so a scan is never matched against its own neighbours); a room taught only once leaves out just the scan
     * itself. Counted against [labelOf] (joined groups count as one).
     */
    fun loo(scans: List<RoomScan>, labelOf: (String) -> String = { it }): RoomLoo {
        val teaches = scans.groupBy { it.room }.mapValues { (_, s) -> s.map { it.teach }.toSet().size }
        val per = HashMap<String, IntArray>()
        val conf = HashMap<Pair<String, String>, Int>()
        val margins = ArrayList<Pair<Double, Boolean>>()
        var right = 0; var of = 0
        for ((i, s) in scans.withIndex()) {
            val rest = if ((teaches[s.room] ?: 0) >= 2) scans.filterIndexed { j, o -> j != i && !(o.room == s.room && o.teach == s.teach) } else scans.filterIndexed { j, _ -> j != i }
            val g = guess(s, rest, labelOf) ?: continue
            val truth = labelOf(s.room)
            val ok = g.room == truth
            val a = per.getOrPut(truth) { IntArray(2) }
            a[1]++; of++
            if (ok) { a[0]++; right++ } else conf[truth to g.room] = (conf[truth to g.room] ?: 0) + 1
            margins += g.margin to ok
        }
        return RoomLoo(per.mapValues { it.value[0] to it.value[1] }, right, of, conf, margins)
    }

    /**
     * The margin a guess must clear to name a room: just above the largest margin of any wrong leave-one-out guess (so every
     * teach guess at or over it was right); 0 when none was wrong.
     */
    fun threshold(loo: RoomLoo): Double = loo.margins.filter { !it.second }.maxOfOrNull { it.first + 0.5 } ?: 0.0

    /**
     * The model: rooms in teach order; while two labels are confused in more than [MERGE] of their scans (both ways together,
     * over both rooms' scans), the worst pair is joined and the leave-one-out run again.
     */
    fun model(scans: List<RoomScan>): RoomModel? {
        val rooms = scans.sortedBy { it.t }.map { it.room }.distinct()
        if (rooms.isEmpty()) return null
        var groups = rooms.map { listOf(it) }
        while (true) {
            val label = groups.flatMap { g -> g.map { it to g.joinToString(" / ") } }.toMap()
            val loo = loo(scans, { label[it] ?: it })
            if (groups.size < 2) return RoomModel(groups, label, loo, threshold(loo))
            val n = groups.associate { g -> g.joinToString(" / ") to scans.count { it.room in g } }
            var worst: Pair<Int, Int>? = null; var share = MERGE
            for (a in groups.indices) for (b in a + 1 until groups.size) {
                val la = groups[a].joinToString(" / "); val lb = groups[b].joinToString(" / ")
                val c = (loo.confused[la to lb] ?: 0) + (loo.confused[lb to la] ?: 0)
                val tot = (n[la] ?: 0) + (n[lb] ?: 0)
                if (tot > 0 && c.toDouble() / tot > share) { share = c.toDouble() / tot; worst = a to b }
            }
            val w = worst ?: return RoomModel(groups, label, loo, threshold(loo))
            groups = groups.filterIndexed { i, _ -> i != w.first && i != w.second } + listOf(groups[w.first] + groups[w.second])
            groups = groups.sortedBy { g -> rooms.indexOf(g.first()) }
        }
    }

    /** The page's rows from the model: each label's teach scans, teaches and leave-one-out result. */
    fun sums(scans: List<RoomScan>, m: RoomModel?): List<RoomSum> {
        if (m == null) return emptyList()
        return m.groups.map { g ->
            val l = g.joinToString(" / ")
            val ss = scans.filter { it.room in g }
            val (r, n) = m.loo.per[l] ?: (0 to 0)
            RoomSum(l, ss.size, g.minOf { room -> ss.filter { it.room == room }.map { it.teach }.toSet().size }, r, n)
        }
    }

    /** A guess the page may show: the room when the model is good and the margin clears its threshold, else null ("Home"). */
    fun confident(scan: RoomScan, scans: List<RoomScan>, m: RoomModel?): String? {
        if (m == null || !m.good) return null
        val g = guess(scan, scans) { m.label[it] ?: it } ?: return null
        return if (g.margin >= m.threshold) g.room else null
    }

    // ------------------------------------------------------------ no flicker: a change needs two guesses in a row

    /** The room shown ([shown], null = just Home) and a different guess waiting for its second in a row ([pending]). */
    data class Smooth(val shown: String? = null, val pending: String? = null, val pendingSet: Boolean = false)

    /** The next state after guess [g] (null = no confident room): the shown room changes only on the second same guess in a row. */
    fun smooth(s: Smooth, g: String?): Smooth = when {
        g == s.shown -> Smooth(s.shown)
        s.pendingSet && g == s.pending -> Smooth(g)
        else -> Smooth(s.shown, g, true)
    }

    // ------------------------------------------------------------ a day's segments

    /**
     * The day's segments from its logged guesses ([t], room; an empty room = at home with no confident room): each room
     * guess stands until the next guess or [STANDS_MS], whichever is first, and never past [end]; touching segments of one
     * room are joined.
     */
    fun segments(guesses: List<Pair<Long, String>>, end: Long): List<RoomSeg> {
        val g = guesses.sortedBy { it.first }
        val out = ArrayList<RoomSeg>()
        for ((i, p) in g.withIndex()) {
            if (p.second.isEmpty() || p.first >= end) continue
            val next = g.getOrNull(i + 1)?.first ?: Long.MAX_VALUE
            val to = min(min(next, p.first + STANDS_MS), end)
            if (to <= p.first) continue
            val last = out.lastOrNull()
            if (last != null && last.room == p.second && last.to >= p.first) out[out.lastIndex] = last.copy(to = max(last.to, to))
            else out += RoomSeg(p.second, p.first, to)
        }
        return out
    }

    /** Minutes per room in a day's segments. */
    fun minutes(segs: List<RoomSeg>): Map<String, Int> = segs.groupBy { it.room }.mapValues { (_, s) -> (s.sumOf { it.to - it.from } / 60_000).toInt() }

    /** Each room's usual: the median hours a day over the days that have any room (null when fewer than 2 such days). */
    fun usual(days: Collection<List<RoomSeg>>): Map<String, Double> {
        val got = days.filter { it.isNotEmpty() }.map { minutes(it) }
        if (got.size < 2) return emptyMap()
        val rooms = got.flatMap { it.keys }.toSet()
        return rooms.associateWith { r -> got.map { (it[r] ?: 0) / 60.0 }.sorted().let { v -> if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2 } }
    }
}
