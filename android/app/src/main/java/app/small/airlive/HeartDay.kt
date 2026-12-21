package app.small.airlive

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 4.1a Heart all day, any range. The band's heart rate reaches the phone two ways: live over Bluetooth while Air Live
 * holds the link (kept here a second at a time), and as samples Google Health syncs into Health Connect. The graph merges
 * them minute by minute (the denser one wins a minute; the two are never averaged), draws gaps as gaps with their
 * reason, and reads any range from 3 minutes to 30 days or a custom span. Pure logic except the live store's files.
 */

/** W10: where a point came from. Both are the band. */
enum class HrSrc(val words: String) { NONE(""), LIVE("from your band · live"), SYNCED("from your band · synced") }

/** Why a stretch has no heart rate (the gap's note). */
enum class GapWhy(val words: String) { BAND_OFF("band off"), NOT_SYNCED("not synced yet") }

data class HrGap(val fromMs: Long, val toMs: Long, val why: GapWhy)

/** A span marked under the heart line: the band's sleep or a session recorded in the app. */
enum class MarkKind(val words: String) { SLEEP("asleep"), SESSION("recording") }
data class HrMark(val fromMs: Long, val toMs: Long, val kind: MarkKind) {
    companion object {
        /** Sleep sessions and recordings as marks in time order; overlapping sleeps (a night shared twice) kept once. */
        fun of(sleeps: List<Sleep>, sessions: List<SessionMeta>): List<HrMark> {
            val out = ArrayList<HrMark>()
            sleeps.sortedBy { it.start }.forEach { s ->
                val a = s.start.toEpochMilli(); val b = s.end.toEpochMilli()
                if (b > a && out.none { it.kind == MarkKind.SLEEP && it.fromMs < b && it.toMs > a }) out += HrMark(a, b, MarkKind.SLEEP)
            }
            sessions.forEach { if (it.end > it.start) out += HrMark(it.start, it.end, MarkKind.SESSION) }
            return out.sortedBy { it.fromMs }
        }
    }
}

// ---------------------------------------------------------------- the app's own live readings

/**
 * The band's live heart rate as Air Live received it, one byte a second per local day (0 = no reading), in
 * `<dir>/<date>.bin`. Today's seconds live in memory and are written in place once a minute ([flush]); a second keeps
 * the newest packet's bpm. App-private, never uploaded.
 */
class LiveHeartStore(private val dir: File, zone: ZoneId? = null) {
    // critic C-5: the time zone is read at every write and read (a flight or a DST change while the app lives); tests fix it
    private val fixedZone = zone
    private val zone: ZoneId get() = fixedZone ?: ZoneId.systemDefault()

    /**
     * A day held in memory: its seconds from [startMs] (the start its file was written from), the span changed since the last
     * write, and whether the file's own seconds are in ([loaded] false while the file could not be read: critic C-27 failure
     * 2, the key store did not answer; it is read and merged in before anything is written, so the day is never replaced by
     * less). [len0] = the length the day had when its start was kept (a write past it = the day grew: [DayStarts.grew]).
     */
    private class Held(val day: LocalDate, val startMs: Long, var secs: ByteArray, val len0: Int, var loaded: Boolean) {
        var lo = Int.MAX_VALUE
        var hi = -1
        val dirty: Boolean get() = hi >= lo
    }

    private var cur: Held? = null
    /** C-27 failure 2: earlier days whose write was refused (History encrypted on, the key store not answering): kept and tried at every flush. */
    private val held = ArrayList<Held>()
    /** C-38: the start each day's file was written from (starts.csv). */
    private val starts = DayStarts(dir)

    /** Bumped with every reading kept (the graph reloads today when it changes). */
    @Volatile var version = 0L
        private set

    private fun file(d: LocalDate) = File(dir, "$d.bin")
    private fun startIn(d: LocalDate, z: ZoneId): Long = d.atStartOfDay(z).toInstant().toEpochMilli()

    @Synchronized
    fun onBpm(tMs: Long, bpm: Int) {
        if (bpm !in MIN_BPM..MAX_BPM) return
        val o = openFor(tMs)
        val i = (tMs - o.startMs) / 1000
        if (i < 0 || i >= CAP_SECS) return
        val k = i.toInt()
        if (k >= o.secs.size) o.secs = o.secs.copyOf(min(CAP_SECS, max(k + 1, o.secs.size + 3_600)))
        if (k >= o.len0) starts.grew(o.day)
        o.secs[k] = bpm.toByte()
        if (k < o.lo) o.lo = k
        if (k > o.hi) o.hi = k
        version++
    }

    /**
     * The day [tMs] falls on in the zone now. Critic C-38: a time-zone change alone keeps the open day and the start its file
     * is written from (a flight from India to London on the same date goes on writing after the morning's seconds, never over
     * them); the next day opens from its midnight in the new zone.
     */
    private fun openFor(tMs: Long): Held {
        val z = zone
        val d = Instant.ofEpochMilli(tMs).atZone(z).toLocalDate()
        cur?.let { if (it.day == d) return it }
        flushLocked()
        cur?.let { if (it.dirty) held += it }
        cur = null
        held.firstOrNull { it.day == d }?.let { held.remove(it); cur = it; return it }
        while (held.size > MAX_HELD) held.removeAt(0)
        val s = starts.keep(d, startIn(d, z), Minutes.minutesIn(d, z) * 60)
        val n = max(s.len, ((startIn(d.plusDays(1), z) - s.ms) / 1000).toInt()).coerceIn(1, CAP_SECS)
        val o = Held(d, s.ms, ByteArray(n), s.len, false)
        load(o)
        cur = o
        return o
    }

    /** Reads [o]'s file under what [o] holds (a second set since stays); false while it cannot be read (the key store). */
    private fun load(o: Held): Boolean {
        val f = file(o.day)
        val b = if (!f.exists()) null else try { SafeIo.read(f) } catch (_: Exception) { return false }
        if (b != null) {
            if (b.size > o.secs.size) o.secs = o.secs.copyOf(min(CAP_SECS, b.size))
            for (i in 0 until min(b.size, o.secs.size)) if (o.secs[i].toInt() == 0) o.secs[i] = b[i]
        }
        o.loaded = true
        return true
    }

    /** Writes the seconds kept since the last flush (only the changed span), the days held back first. */
    @Synchronized
    fun flush() = flushLocked()

    private fun flushLocked() {
        val it = held.iterator()
        while (it.hasNext()) if (write(it.next())) it.remove()
        cur?.let { write(it) }
        starts.flush()
    }

    /** C-27 failure 2: true = written (or nothing to write); false = kept for the next flush (never written plain, never as less). */
    private fun write(o: Held): Boolean {
        if (!o.dirty) return true
        if (!o.loaded && !load(o)) return false
        starts.keep(o.day, o.startMs, o.len0) // a start not kept while starts.csv could not be read is kept now
        return try {
            dir.mkdirs()
            // 4.14 Z1: in place as before, or one sealed patch record while History encrypted is on
            SafeIo.patch(file(o.day), o.lo, o.secs.copyOfRange(o.lo, o.hi + 1)) { o.secs }
            o.lo = Int.MAX_VALUE
            o.hi = -1
            true
        } catch (_: Exception) { false }
    }

    /** True while seconds wait to be written (the key store did not answer: C-27 failure 2). */
    @Synchronized
    fun waiting(): Boolean = held.any { it.dirty } || cur?.let { it.dirty && !it.loaded } == true

    /**
     * 5.2 V10 (B10): the seconds of the day you lived ([DayClock]: from the day's end to the next), joined from the two
     * calendar days' files; index 0 = [DayClock.startOf] ([d]). [end] 0 = [seconds] ([d]) itself.
     */
    @Synchronized
    fun lived(d: LocalDate, end: Int = DayClock.endMin): ByteArray? = DayClock.livedSecs(d, zone, { seconds(it) }, end)

    private fun mem(d: LocalDate): Held? = cur?.takeIf { it.day == d } ?: held.firstOrNull { it.day == d }

    /** A day's seconds as kept and the start they run from (memory first), or null. */
    private fun raw(d: LocalDate, z: ZoneId): Pair<Long, ByteArray>? {
        mem(d)?.let { return it.startMs to it.secs }
        val f = file(d)
        if (!f.exists()) return null
        val b = (try { SafeIo.read(f) } catch (_: Exception) { null }) ?: return null
        return (starts.of(d)?.ms ?: startIn(d, z)) to b
    }

    /**
     * One local day's seconds (bpm, 0 = none) from its midnight in the zone now, as a copy, or null when nothing was kept that
     * day. Critic C-38: a day kept in another time zone (or one that ran on past its end there) has its seconds placed by its
     * own file's start, joined with the days beside it, so nothing moves to the wrong hour after a flight.
     */
    @Synchronized
    fun seconds(d: LocalDate): ByteArray? {
        val z = zone
        val from = startIn(d, z)
        val n = Minutes.minutesIn(d, z) * 60
        val near = listOf(d.minusDays(1), d, d.plusDays(1))
        if (near.none { starts.moved(it, startIn(it, z)) }) {
            mem(d)?.let { o -> return if (o.secs.any { it.toInt() != 0 }) o.secs.copyOf(n) else null }
            val f = file(d)
            if (!f.exists()) return null
            return try { (SafeIo.read(f) ?: return null).copyOf(n) } catch (_: Exception) { null }
        }
        val out = ByteArray(n)
        var any = false
        for (e in near) {
            val (s, b) = raw(e, z) ?: continue
            val shift = ((s - from) / 1000).toInt()
            for (i in b.indices) {
                val v = b[i]
                if (v.toInt() == 0) continue
                val k = i + shift
                if (k in 0 until n) { out[k] = v; any = true }
            }
        }
        return if (any) out else null
    }

    /** The days with a file (or seconds in memory), oldest first. */
    @Synchronized
    fun days(): List<LocalDate> {
        val out = dir.listFiles()?.mapNotNull { f ->
            if (!f.name.endsWith(".bin")) null else try { LocalDate.parse(f.name.removeSuffix(".bin")) } catch (_: Exception) { null }
        }.orEmpty().toMutableSet()
        (listOfNotNull(cur) + held).forEach { o -> if (o.secs.any { b -> b.toInt() != 0 }) out += o.day }
        return out.sorted()
    }

    /** The [n] seconds up to and including the one holding [nowMs] (index n − 1), bpm or 0. Today's only (opens today's file). */
    @Synchronized
    fun last(nowMs: Long, n: Int): IntArray {
        val out = IntArray(n)
        val o = openFor(nowMs)
        val end = (nowMs - o.startMs) / 1000
        for (k in 0 until n) {
            val i = end - (n - 1 - k)
            if (i in o.secs.indices) out[k] = o.secs[i.toInt()].toInt() and 0xFF
        }
        return out
    }

    /** M10: drops the days before [date]. */
    @Synchronized
    fun deleteBefore(date: LocalDate) {
        days().filter { it.isBefore(date) }.forEach { d ->
            mem(d)?.let { o -> o.secs.fill(0); o.lo = Int.MAX_VALUE; o.hi = -1 }
            held.removeAll { it.day == d }
            file(d).delete()
        }
        starts.dropBefore(date)
    }

    /** M10: drops everything kept. */
    @Synchronized
    fun deleteAll() {
        dir.listFiles()?.forEach { it.delete() }
        held.clear()
        starts.clear()
        cur?.let { o ->
            o.secs.fill(0); o.lo = Int.MAX_VALUE; o.hi = -1; o.loaded = true
            starts.keep(o.day, o.startMs, o.len0)
        }
        version++
    }

    @Synchronized
    fun bytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        const val MIN_BPM = 25
        const val MAX_BPM = 250
        /** C-38: a day's file holds at most 50 hours (a calendar date lasts that long at most across the world's zones). */
        const val CAP_SECS = 50 * 3600
        /** C-27 failure 2: days held back in memory at most (the key store down for days: the oldest go). */
        const val MAX_HELD = 3
    }
}

/**
 * Critic C-38: the start instant each day's file of a live store was written from, and its length then (`<dir>/starts.csv`,
 * one "date,epoch ms,length" line a day, ",g" added once the day ran on past that length; through SafeIo). A file keeps
 * its start when the phone's time zone changes (a flight): its readings are placed by that start when read in another
 * zone. A day with no line (kept before 5.2) starts at its midnight in the zone it is read in, as before.
 */
internal class DayStarts(private val dir: File) {
    class Kept(val ms: Long, val len: Int, var grown: Boolean = false)

    private var map: HashMap<LocalDate, Kept>? = null
    private val waiting = StringBuilder()
    private fun file() = File(dir, NAME)

    /** Every day's kept start; null while the file cannot be read (the key store), tried again next time. */
    private fun all(): HashMap<LocalDate, Kept>? {
        map?.let { return it }
        val m = HashMap<LocalDate, Kept>()
        val f = file()
        if (f.exists()) {
            val ls = try { SafeIo.lines(f) } catch (_: Exception) { return null } ?: emptyList()
            for (l in ls) {
                val p = l.trim().split(',')
                val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { continue }
                val ms = p.getOrNull(1)?.toLongOrNull() ?: continue
                val len = p.getOrNull(2)?.toIntOrNull() ?: continue
                val k = m.getOrPut(d) { Kept(ms, len) } // the first line of a day holds its start
                if (p.getOrNull(3) == "g") k.grown = true
            }
        }
        map = m
        return m
    }

    fun of(d: LocalDate): Kept? = all()?.get(d)

    /** True when [d]'s readings do not sit inside its day in the zone read now ([zoneStart]: its midnight there). */
    fun moved(d: LocalDate, zoneStart: Long): Boolean = of(d)?.let { it.ms != zoneStart || it.grown } ?: false

    /** [d]'s kept start, or [ms] / [len] kept now (written at the next [flush]). Not readable now: [ms] as it is, not kept. */
    fun keep(d: LocalDate, ms: Long, len: Int): Kept {
        val m = all() ?: return Kept(ms, len)
        m[d]?.let { return it }
        val k = Kept(ms, len)
        m[d] = k
        waiting.append(d).append(',').append(ms).append(',').append(len).append('\n')
        return k
    }

    /** [d] ran on past the length kept with its start (a flight west): read beside the days next to it from now on. */
    fun grew(d: LocalDate) {
        val k = all()?.get(d) ?: return
        if (k.grown) return
        k.grown = true
        waiting.append(d).append(',').append(k.ms).append(',').append(k.len).append(",g\n")
    }

    fun flush() {
        if (waiting.isEmpty()) return
        try {
            dir.mkdirs()
            SafeIo.append(file(), waiting.toString().toByteArray())
            waiting.setLength(0)
        } catch (_: Exception) {}
    }

    fun dropBefore(date: LocalDate) {
        val m = all() ?: return
        if (m.keys.none { it.isBefore(date) }) return
        m.keys.removeAll { it.isBefore(date) }
        try {
            dir.mkdirs()
            SafeIo.writeAtomic(file(), m.entries.sortedBy { it.key }.joinToString("") { (d, k) -> "$d,${k.ms},${k.len}${if (k.grown) ",g" else ""}\n" }.toByteArray())
            waiting.setLength(0)
        } catch (_: Exception) {}
    }

    /** After Delete all removed the folder. */
    fun clear() {
        map = HashMap()
        waiting.setLength(0)
    }

    companion object {
        const val NAME = "starts.csv"
    }
}

// ---------------------------------------------------------------- one day, both sources merged

/**
 * One day minute by minute from its start ([startMs]: local midnight, or the day's end when your day ends later, 5.2 V10):
 * the chosen minute's mean, lowest and highest bpm (0 = none) and its source; the live seconds when Air Live held the link
 * that day; the gaps (3 minutes or more) up to [upTo].
 */
class HeartDay(
    val date: LocalDate, val startMs: Long,
    val bpm: IntArray, val lo: IntArray, val hi: IntArray, val src: ByteArray,
    val secs: ByteArray?, val upTo: Int, val gaps: List<HrGap>,
    /** Round 6 P-74: the synced (Google Health) minute means alone, 0 = none; [bpm] lets live win where it has more readings. */
    val synced: IntArray? = null,
) {
    val minutes: Int get() = bpm.size
    fun has(): Boolean = bpm.any { it > 0 }
    fun count(s: HrSrc): Int = src.count { it.toInt() == s.ordinal }
    /** Per-minute values with null for no reading (the shape Zones.minutes and the older sections take). */
    fun perMinute(): List<Int?> = List(min(upTo, bpm.size)) { bpm[it].takeIf { v -> v > 0 } }
    fun srcAt(m: Int): HrSrc = HrSrc.entries[src[m].toInt()]
}

object HeartMerge {
    /** A hole of 1 or 2 minutes is joined over; 3 minutes or more is a gap. */
    const val GAP_MIN = 3

    /** Readings in each minute of a day's live seconds, with their mean, lowest and highest. */
    class MinStats(val mean: IntArray, val lo: IntArray, val hi: IntArray, val n: IntArray)

    fun minuteStats(secs: ByteArray, minutes: Int): MinStats {
        val mean = IntArray(minutes); val lo = IntArray(minutes); val hi = IntArray(minutes); val n = IntArray(minutes)
        for (m in 0 until minutes) {
            var sum = 0; var c = 0; var l = 255; var h = 0
            val a = m * 60
            val b = min(a + 60, secs.size)
            for (i in a until b) {
                val v = secs[i].toInt() and 0xFF
                if (v == 0) continue
                sum += v; c++
                if (v < l) l = v
                if (v > h) h = v
            }
            if (c > 0) { mean[m] = (sum.toDouble() / c).roundToInt(); lo[m] = l; hi[m] = h; n[m] = c }
        }
        return MinStats(mean, lo, hi, n)
    }

    /**
     * Merges a day: for each minute the source with more readings in it (live wins a tie: its seconds can be zoomed);
     * Health Connect minutes without a count (older files) count as one reading. Never an average of the two.
     * [hcNewest] = the newest heart rate reading Google Health has synced: a gap after it is "not synced yet", a gap
     * inside the synced span is "band off" (the band had no reading to sync). [nowMs] ends today.
     * 5.2 V10 (B10): the day runs from [DayClock.startOf] ([date], [end]) to the next day's; [live] and [hc] are indexed from
     * there (the lived arrays: [day] joins them from the calendar days kept). [end] 0 = midnight to midnight, as before.
     */
    fun merge(date: LocalDate, zone: ZoneId, live: ByteArray?, hc: Minutes?, hcNewest: Instant?, nowMs: Long, end: Int = DayClock.endMin): HeartDay {
        val startMs = DayClock.startMs(date, zone, end)
        val n = DayClock.minutesIn(date, zone, end)
        val upTo = ((nowMs - startMs) / 60_000).coerceIn(0, n.toLong()).toInt()
        val ls = live?.let { minuteStats(it, n) }
        val bpm = IntArray(n); val lo = IntArray(n); val hi = IntArray(n); val src = ByteArray(n)
        for (m in 0 until n) {
            val ln = ls?.n?.get(m) ?: 0
            val hv = hc?.hr?.getOrNull(m) ?: 0
            val hn = if (hv <= 0) 0 else hc?.n?.getOrNull(m)?.coerceAtLeast(1) ?: 1
            when {
                ln == 0 && hn == 0 -> {}
                ln >= hn -> { bpm[m] = ls!!.mean[m]; lo[m] = ls.lo[m]; hi[m] = ls.hi[m]; src[m] = HrSrc.LIVE.ordinal.toByte() }
                else -> {
                    bpm[m] = hv
                    lo[m] = hc!!.lo?.getOrNull(m)?.takeIf { it > 0 } ?: hv
                    hi[m] = hc.hi?.getOrNull(m)?.takeIf { it > 0 } ?: hv
                    src[m] = HrSrc.SYNCED.ordinal.toByte()
                }
            }
        }
        val synced = hc?.let { h -> IntArray(n) { m -> h.hr.getOrNull(m)?.coerceAtLeast(0) ?: 0 } }
        return HeartDay(date, startMs, bpm, lo, hi, src, live, upTo, gaps(bpm, upTo, startMs, hcNewest?.toEpochMilli()), synced)
    }

    /**
     * 5.2 V10 (B10): the day you lived merged from what is kept per calendar day: [live] and [hc] give a calendar day's live
     * seconds and Health Connect minutes; the two days the lived day spans are joined (DayClock), then merged. Null when
     * neither source holds anything for it.
     */
    fun day(
        date: LocalDate, zone: ZoneId, live: (LocalDate) -> ByteArray?, hc: (LocalDate) -> Minutes?, hcNewest: Instant?, nowMs: Long,
        end: Int = DayClock.endMin,
    ): HeartDay? {
        val l = DayClock.livedSecs(date, zone, live, end)
        val m = DayClock.lived(date, zone, hc, end)
        if (l == null && m == null) return null
        return merge(date, zone, l, m, hcNewest, nowMs, end)
    }

    /** Runs of [GAP_MIN] or more empty minutes before [upTo], with their reason. A day with no reading at all has one gap. */
    fun gaps(bpm: IntArray, upTo: Int, startMs: Long, hcNewestMs: Long?): List<HrGap> {
        val out = ArrayList<HrGap>()
        var m = 0
        while (m < upTo) {
            if (bpm[m] > 0) { m++; continue }
            var e = m
            while (e < upTo && bpm[e] == 0) e++
            if (e - m >= GAP_MIN) {
                val a = startMs + m * 60_000L
                out += HrGap(a, startMs + e * 60_000L, if (hcNewestMs == null || a >= hcNewestMs) GapWhy.NOT_SYNCED else GapWhy.BAND_OFF)
            }
            m = e
        }
        return out
    }
}

// ---------------------------------------------------------------- ranges

/** The chips, in order. [days] = whole local days shown; [spanMs] = a window ending now. */
enum class HrRange(val chip: String, val days: Int, val spanMs: Long) {
    LIVE("3 min", 0, 180_000L), H1("1 h", 0, 3_600_000L), H6("6 h", 0, 21_600_000L), DAY("Day", 1, 0L),
    D3("3 days", 3, 0L), D5("5 days", 5, 0L), D7("7 days", 7, 0L), D30("30 days", 30, 0L), CUSTOM("Custom", 0, 0L);

    val multiDay: Boolean get() = days > 1 || this == CUSTOM

    /** 5.2 row 16a: the chip's whole words for TalkBack (the chip itself may write "3 min", "1 h"). */
    val said: String get() = when (this) {
        LIVE -> "3 minutes"; H1 -> "1 hour"; H6 -> "6 hours"; DAY -> "Day"; D3 -> "3 days"; D5 -> "5 days"; D7 -> "7 days"
        D30 -> "30 days"; CUSTOM -> "Custom dates"
    }
}

/** What the graph shows: a chip, how many steps back from now, and the custom dates. */
data class HrPick(val range: HrRange = HrRange.DAY, val back: Int = 0, val from: LocalDate? = null, val to: LocalDate? = null)

/**
 * The time shown ([fromMs] to [toMs]), its days, and the fixed time bin of the min-max bars. 5.2 V10: [endMin] = the day's
 * end the window was cut with (0 = midnight): its days run from that clock time to the next day's.
 */
data class HrWindow(val fromMs: Long, val toMs: Long, val days: List<LocalDate>, val binMs: Long, val endMin: Int = 0) {
    val spanMs: Long get() = toMs - fromMs
}

object HrRanges {
    /** Bars per range: Day 20 min, 5 days 2 h; the others a bin that gives about 60 to 90 bars. */
    fun binMs(r: HrRange, spanMs: Long): Long = when (r) {
        HrRange.LIVE -> 3_000L
        HrRange.H1 -> 60_000L
        HrRange.H6 -> 5 * 60_000L
        HrRange.DAY -> 20 * 60_000L
        HrRange.D3 -> 60 * 60_000L
        HrRange.D5, HrRange.D7 -> 2 * 60 * 60_000L
        HrRange.D30 -> 8 * 60 * 60_000L
        HrRange.CUSTOM -> niceBin(spanMs / 75)
    }

    private val NICE = longArrayOf(1, 2, 5, 10, 15, 20, 30, 60, 120, 180, 240, 360, 480, 720, 1440, 2880, 4320, 10080).map { it * 60_000L }

    /** The smallest round bin at or above [ms]. */
    fun niceBin(ms: Long): Long = NICE.firstOrNull { it >= ms } ?: (ceil(ms / 86_400_000.0).toLong() * 86_400_000L)

    /** 5.2 V10 (B10): the days run from the day's end ([end], DayClock) to the next; [end] 0 = midnight to midnight. */
    fun window(p: HrPick, nowMs: Long, zone: ZoneId, end: Int = DayClock.endMin): HrWindow {
        val today = DayClock.dayOfMs(nowMs, zone, end)
        fun start(d: LocalDate) = DayClock.startMs(d, zone, end)
        val r = p.range
        val (a, b) = when {
            r.spanMs > 0 -> {
                val end = nowMs - p.back * r.spanMs
                (end - r.spanMs) to end
            }
            r == HrRange.CUSTOM -> {
                val to = (p.to ?: today).let { if (it.isAfter(today)) today else it }
                val from = (p.from ?: to).let { if (it.isAfter(to)) to else it }
                start(from) to start(to.plusDays(1))
            }
            else -> {
                val to = today.minusDays(p.back.toLong() * r.days)
                start(to.minusDays(r.days - 1L)) to start(to.plusDays(1))
            }
        }
        val days = ArrayList<LocalDate>()
        var d = DayClock.dayOfMs(a, zone, end)
        while (start(d) < b) { days += d; d = d.plusDays(1) }
        return HrWindow(a, b, days, binMs(r, b - a), end)
    }

    /** One step back (−1) or forward (+1); forward stops at now, back at the first day held ([first]). */
    fun step(p: HrPick, dir: Int, today: LocalDate, first: LocalDate?): HrPick {
        if (p.range == HrRange.CUSTOM) {
            val to = p.to ?: today
            val from = p.from ?: to
            val len = to.toEpochDay() - from.toEpochDay() + 1
            val nTo = to.plusDays(dir * len)
            if (dir > 0 && from.plusDays(len).isAfter(today)) return p
            if (dir < 0 && first != null && nTo.isBefore(first)) return p
            return p.copy(from = from.plusDays(dir * len), to = nTo)
        }
        val back = p.back - dir
        if (back < 0) return p
        if (dir < 0 && first != null && p.range.days > 0) {
            val to = today.minusDays(back.toLong() * p.range.days)
            if (to.isBefore(first)) return p
        }
        return p.copy(back = back)
    }

    fun canForward(p: HrPick, today: LocalDate): Boolean =
        if (p.range == HrRange.CUSTOM) (p.to ?: today).isBefore(today) else p.back > 0
}

/**
 * 4.2 G16 one chart, every scale: a pinch past the edges of the shown range steps the same graph out to the next range
 * (3 min -> 1 h -> 6 h -> Day -> 3 -> 5 -> 7 -> 30 days), each holding the moment under the fingers; a pinch into one
 * day or less of a several-day range steps in to that Day, where the pinch goes on down to minutes and the seconds
 * Air Live heard live. [atMs] = the time under the pinch's centre.
 */
object HrScale {
    private val order = listOf(HrRange.LIVE, HrRange.H1, HrRange.H6, HrRange.DAY, HrRange.D3, HrRange.D5, HrRange.D7, HrRange.D30)

    fun out(p: HrPick, atMs: Long, nowMs: Long, zone: ZoneId, end: Int = DayClock.endMin): HrPick? {
        val i = order.indexOf(p.range).let { if (p.range == HrRange.CUSTOM) order.indexOf(HrRange.D7) else it }
        if (i < 0 || i >= order.lastIndex) return null
        return holding(order[i + 1], atMs, nowMs, zone, end)
    }

    /** Into the Day under the pinch (from a range of several days), else null. */
    fun into(p: HrPick, atMs: Long, nowMs: Long, zone: ZoneId, end: Int = DayClock.endMin): HrPick? =
        if (!p.range.multiDay) null else holding(HrRange.DAY, atMs, nowMs, zone, end)

    /**
     * The [r] window that holds [atMs] (spans end at now or one span back; day ranges are counted back from today, days
     * cut at the day's end [end], 5.2 V10).
     */
    fun holding(r: HrRange, atMs: Long, nowMs: Long, zone: ZoneId, end: Int = DayClock.endMin): HrPick {
        val at = minOf(atMs, nowMs)
        if (r.spanMs > 0) return HrPick(r, ((nowMs - at) / r.spanMs).toInt().coerceAtLeast(0))
        val today = DayClock.dayOfMs(nowMs, zone, end)
        val day = DayClock.dayOfMs(at, zone, end)
        val ago = (today.toEpochDay() - day.toEpochDay()).toInt().coerceAtLeast(0)
        return HrPick(r, ago / r.days)
    }
}

// ---------------------------------------------------------------- the series the graph draws

/**
 * Evenly spaced values from [t0] every [stepMs] (NaN = no reading), each with its minute's lowest and highest, its
 * source, and [gapBefore] = a gap of [HeartMerge.GAP_MIN] minutes or more ends at this point (the line starts again).
 */
class HrSeries(val t0: Long, val stepMs: Long, val v: FloatArray, val lo: FloatArray, val hi: FloatArray, val src: ByteArray, val gapBefore: BooleanArray) {
    val size: Int get() = v.size
    fun tAt(i: Int): Long = t0 + i * stepMs
    fun indexAt(t: Long): Int = ((t - t0) / stepMs).toInt()

    companion object {
        fun empty(t0: Long, stepMs: Long) = HrSeries(t0, stepMs, FloatArray(0), FloatArray(0), FloatArray(0), ByteArray(0), BooleanArray(0))

        /** Marks where a gap ends: a value whose previous value is at least [gapMs] earlier. */
        fun gapFlags(v: FloatArray, stepMs: Long, gapMs: Long = HeartMerge.GAP_MIN * 60_000L): BooleanArray {
            val out = BooleanArray(v.size)
            var last = -1
            for (i in v.indices) {
                if (v[i].isNaN()) continue
                out[i] = last < 0 || (i - last - 1) * stepMs >= gapMs
                last = i
            }
            return out
        }
    }
}

/** Fixed time bins: each bin's lowest, highest and mean (NaN = empty), from [t0] every [binMs]. */
class HrBins(val t0: Long, val binMs: Long, val lo: FloatArray, val hi: FloatArray, val mean: FloatArray) {
    val size: Int get() = mean.size
}

/** The numbers under the graph for the range shown. Low and high are minutes' means, with their time. */
data class HrStats(
    val low: Int?, val lowAt: Long, val avg: Int?, val high: Int?, val highAt: Long,
    /** Points in each zone 0..5 (null without zones), in units of [stepMs]. */
    val zones: IntArray?, val stepMs: Long,
    val points: Int, val live: Int, val synced: Int,
) {
    val hours: Double get() = points * stepMs / 3_600_000.0
}

/** One day of an overlay: its own series on a 24-hour axis (t0 = its start: midnight, or the day's end, 5.2 V10). */
class HrDayLine(val date: LocalDate, val series: HrSeries, val today: Boolean)

/** Everything one range needs, worked out off the main thread. */
class HrView(
    val pick: HrPick, val win: HrWindow, val min: HrSeries, val fine: HrSeries?, val bins: HrBins, val stats: HrStats,
    val gaps: List<HrGap>, val days: List<HrDayLine>, val rest: Pair<Int, LocalDate>?, val nowMs: Long,
    val marks: List<HrMark> = emptyList(),
) {
    val empty: Boolean get() = stats.points == 0
    /** 4.2b: what the pro styles add (set once by the loader, off the main thread, before the view is shown). */
    var pro: ProExtra? = null
    /** 4.2c: lanes, rises, recovery, zones by hour, day numbers ... (set by the loader with [pro]). */
    var data: DataExtra? = null
    /** 5.2 row 16a: your usual for the redesigned graph's band in the Clear style (the pro styles have it in [pro]). */
    var usual: ProUsual? = null
    private var snapCache: List<ProEvent>? = null
    /** The moments the scrub snaps to (the events, rise peaks, recovery ends, notes), worked out once per view. */
    fun snaps(): List<ProEvent> = snapCache ?: snapEvents(this).also { if (data != null) snapCache = it }
    /** The newest point's time (the now-dot), when the range reaches now. */
    val lastAt: Long? get() = (min.size - 1 downTo 0).firstOrNull { !min.v[it].isNaN() }?.let { min.tAt(it) }
}

object HrLoad {
    /**
     * Builds a range: minute series over the window from [day] (merged days), seconds when the window is a day or less
     * and live seconds exist ([live3] = the last 180 seconds for the 3-minute chip), fixed bins, stats with [zones], the
     * gaps inside the window and, for 2 to 7 days, one line per day for the overlay.
     */
    fun view(
        p: HrPick, nowMs: Long, zone: ZoneId, zones: Zones?, day: (LocalDate) -> HeartDay?, rest: Pair<Int, LocalDate>?, live3: IntArray? = null,
        marks: List<HrMark> = emptyList(), end: Int = DayClock.endMin,
    ): HrView {
        val w = HrRanges.window(p, nowMs, zone, end)
        val hd = w.days.mapNotNull(day)
        val mk = marks.filter { it.toMs > w.fromMs && it.fromMs < w.toMs }
            .map { it.copy(fromMs = max(it.fromMs, w.fromMs), toMs = min(it.toMs, w.toMs)) }
        if (p.range == HrRange.LIVE) {
            val secs = live3 ?: IntArray(180)
            val t0 = w.toMs - (secs.size - 1) * 1000L
            val v = FloatArray(secs.size) { if (secs[it] > 0) secs[it].toFloat() else Float.NaN }
            val s = HrSeries(t0, 1000L, v, v.copyOf(), v.copyOf(), ByteArray(v.size) { if (v[it].isNaN()) 0 else HrSrc.LIVE.ordinal.toByte() }, HrSeries.gapFlags(v, 1000L, 15_000L))
            return HrView(p, w.copy(fromMs = t0 - 1000L), s, s, bins(s, w.copy(fromMs = t0 - 1000L)), stats(s, zones), emptyList(), emptyList(), rest, nowMs, mk)
        }
        val min = minuteSeries(w, hd)
        val fine = if (w.spanMs <= 26 * 3_600_000L && hd.any { it.secs != null }) secondSeries(w, hd) else null
        val gaps = hd.flatMap { it.gaps }.filter { it.toMs > w.fromMs && it.fromMs < w.toMs }
            .map { it.copy(fromMs = max(it.fromMs, w.fromMs), toMs = min(it.toMs, w.toMs)) }
        val today = DayClock.dayOfMs(nowMs, zone, w.endMin)
        val lines = if (w.days.size in 2..7) w.days.map { d ->
            val h = hd.firstOrNull { it.date == d }
            val dw = HrWindow(DayClock.startMs(d, zone, w.endMin), DayClock.startMs(d.plusDays(1), zone, w.endMin), listOf(d), w.binMs, w.endMin)
            HrDayLine(d, minuteSeries(dw, listOfNotNull(h)), d == today)
        } else emptyList()
        return HrView(p, w, min, fine, bins(min, w), stats(min, zones), gaps, lines, rest, nowMs, mk)
    }

    /** One value a minute over the window from the merged days (NaN where none). */
    fun minuteSeries(w: HrWindow, days: List<HeartDay>): HrSeries {
        val t0 = w.fromMs - Math.floorMod(w.fromMs, 60_000L)
        val n = ((w.toMs - t0 + 59_999) / 60_000L).toInt().coerceAtLeast(0)
        val v = FloatArray(n) { Float.NaN }; val lo = FloatArray(n) { Float.NaN }; val hi = FloatArray(n) { Float.NaN }; val src = ByteArray(n)
        for (d in days) for (m in 0 until min(d.upTo, d.minutes)) {
            if (d.bpm[m] <= 0) continue
            val i = ((d.startMs + m * 60_000L - t0) / 60_000L).toInt()
            if (i !in 0 until n) continue
            v[i] = d.bpm[m].toFloat(); lo[i] = d.lo[m].toFloat(); hi[i] = d.hi[m].toFloat(); src[i] = d.src[m]
        }
        return HrSeries(t0, 60_000L, v, lo, hi, src, HrSeries.gapFlags(v, 60_000L))
    }

    /** One value a second: the live second where Air Live had one, else its minute's synced value. */
    fun secondSeries(w: HrWindow, days: List<HeartDay>): HrSeries {
        val t0 = w.fromMs - Math.floorMod(w.fromMs, 1000L)
        val n = ((w.toMs - t0) / 1000L).toInt().coerceAtLeast(0)
        val v = FloatArray(n) { Float.NaN }; val src = ByteArray(n)
        for (d in days) {
            val a = max(0L, (t0 - d.startMs) / 1000L).toInt()
            val b = min(d.minutes * 60L, (w.toMs - d.startMs) / 1000L).toInt()
            for (sIdx in a until b) {
                val i = ((d.startMs + sIdx * 1000L - t0) / 1000L).toInt()
                if (i !in 0 until n) continue
                val live = d.secs?.getOrNull(sIdx)?.toInt()?.and(0xFF) ?: 0
                val m = sIdx / 60
                if (live > 0) { v[i] = live.toFloat(); src[i] = HrSrc.LIVE.ordinal.toByte() }
                else if (m < d.upTo && d.bpm[m] > 0 && d.src[m].toInt() == HrSrc.SYNCED.ordinal) { v[i] = d.bpm[m].toFloat(); src[i] = HrSrc.SYNCED.ordinal.toByte() }
            }
        }
        return HrSeries(t0, 1000L, v, v.copyOf(), v.copyOf(), src, HrSeries.gapFlags(v, 1000L))
    }

    /** Fixed bins from the window's start: lowest of the lows, highest of the highs, mean of the values. */
    fun bins(s: HrSeries, w: HrWindow): HrBins {
        val n = ((w.toMs - w.fromMs + w.binMs - 1) / w.binMs).toInt().coerceAtLeast(0)
        val lo = FloatArray(n) { Float.NaN }; val hi = FloatArray(n) { Float.NaN }; val sum = DoubleArray(n); val c = IntArray(n)
        for (i in 0 until s.size) {
            val x = s.v[i]
            if (x.isNaN()) continue
            val b = ((s.tAt(i) - w.fromMs) / w.binMs).toInt()
            if (b !in 0 until n) continue
            val l = if (s.lo[i].isNaN()) x else s.lo[i]
            val h = if (s.hi[i].isNaN()) x else s.hi[i]
            if (lo[b].isNaN() || l < lo[b]) lo[b] = l
            if (hi[b].isNaN() || h > hi[b]) hi[b] = h
            sum[b] += x; c[b]++
        }
        return HrBins(w.fromMs, w.binMs, lo, hi, FloatArray(n) { if (c[it] == 0) Float.NaN else (sum[it] / c[it]).toFloat() })
    }

    fun stats(s: HrSeries, zones: Zones?): HrStats {
        var lo = Float.NaN; var loAt = 0L; var hi = Float.NaN; var hiAt = 0L; var sum = 0.0; var n = 0; var live = 0; var synced = 0
        val zc = zones?.let { IntArray(6) }
        for (i in 0 until s.size) {
            val x = s.v[i]
            if (x.isNaN()) continue
            n++; sum += x
            if (lo.isNaN() || x < lo) { lo = x; loAt = s.tAt(i) }
            if (hi.isNaN() || x > hi) { hi = x; hiAt = s.tAt(i) }
            when (s.src[i].toInt()) { HrSrc.LIVE.ordinal -> live++; HrSrc.SYNCED.ordinal -> synced++ }
            if (zc != null) zc[zones.zoneOf(x.roundToInt())]++
        }
        return HrStats(
            if (n == 0) null else lo.roundToInt(), loAt, if (n == 0) null else (sum / n).roundToInt(), if (n == 0) null else hi.roundToInt(), hiAt,
            zc, s.stepMs, n, live, synced,
        )
    }
}

// ---------------------------------------------------------------- the envelope the line is drawn from

object HrEnvelope {
    /** Floats per column in [build]'s output: first, the earlier of low / high, the later, last, and 1 when a gap ends in it. */
    const val W = 5

    /**
     * M4 decimation per pixel column: for each of [cols] columns over [fromMs, toMs), the first, lowest, highest and
     * last value of the series points in it (the lowest and highest in the order they came), NaN where a column has
     * none. Drawing these as one polyline looks the same as drawing every point, for any number of points. O(points).
     */
    fun build(s: HrSeries, fromMs: Double, toMs: Double, cols: Int, out: FloatArray): Int {
        java.util.Arrays.fill(out, 0, cols * W, Float.NaN)
        if (s.size == 0 || cols <= 0 || toMs <= fromMs) return 0
        val per = (toMs - fromMs) / cols
        val i0 = max(0, ((fromMs - s.t0) / s.stepMs).toInt() - 1)
        val i1 = min(s.size - 1, ((toMs - s.t0) / s.stepMs).toInt() + 1)
        var filled = 0
        var c = -1
        var mn = 0f; var mx = 0f; var mnI = 0; var mxI = 0
        fun close() {
            if (c < 0) return
            val o = c * W
            if (mnI <= mxI) { out[o + 1] = mn; out[o + 2] = mx } else { out[o + 1] = mx; out[o + 2] = mn }
        }
        for (i in i0..i1) {
            val x = s.v[i]
            if (x.isNaN()) continue
            val t = s.t0 + i * s.stepMs.toDouble()
            if (t < fromMs || t >= toMs) continue
            val col = ((t - fromMs) / per).toInt().coerceIn(0, cols - 1)
            if (col != c) {
                close()
                c = col
                val o = c * W
                out[o] = x; out[o + 3] = x; out[o + 4] = if (s.gapBefore[i]) 1f else 0f
                mn = x; mx = x; mnI = i; mxI = i
                filled++
            } else {
                out[c * W + 3] = x
                if (x < mn) { mn = x; mnI = i }
                if (x > mx) { mx = x; mxI = i }
                if (s.gapBefore[i]) out[c * W + 4] = 1f
            }
        }
        close()
        return filled
    }

    /** The index of the point nearest time [t] (within one step), for the scrub readout and the pen head. */
    fun indexNear(s: HrSeries, t: Double): Int? {
        if (s.size == 0) return null
        val i = ((t - s.t0) / s.stepMs).roundToInt()
        for (k in intArrayOf(i, i - 1, i + 1)) if (k in 0 until s.size && !s.v[k].isNaN()) return k
        return null
    }
}

/** The band's resting heart rate for a day: that day's own, else the newest before it, with its date (never "–" while any exists). */
object RestPick {
    fun pick(upTo: LocalDate, rests: Map<LocalDate, Int>): Pair<Int, LocalDate>? =
        // 6.0 C-66: never older than HeartFacts.REST_DAYS before the day (the band's 30-day history), as HeartFacts.rest picks
        rests.filterKeys { !it.isAfter(upTo) && !it.isBefore(upTo.minusDays(HeartFacts.REST_DAYS)) }.maxByOrNull { it.key }?.let { it.value to it.key }

    /** "58 bpm · yesterday", "58 bpm · Mon 7 Dec", or "58 bpm" for [today]. */
    fun words(r: Pair<Int, LocalDate>, today: LocalDate): String = "${r.first} bpm" + when (r.second) {
        today -> ""
        today.minusDays(1) -> " · yesterday"
        else -> " · " + Fmt.date(r.second, today)
    }
}
