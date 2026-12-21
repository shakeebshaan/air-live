package app.small.airlive

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TreeMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * Air Live 3.1 "Insights": the app's own day history. Health Connect gives an app only the days it is allowed to see
 * (30 days before the first grant, or older with its history permission), so Air Live keeps what it has read: one
 * summary line per day and, for recent days, the band's heart rate and steps minute by minute. Everything here is in
 * the app's private storage, excluded from backup and transfer, and never uploaded.
 */

/** One sleep session: the main night or a nap. Minutes asleep and the stages (null = shared without stages). */
data class Sleep(
    val start: Instant, val end: Instant, val asleep: Int,
    val deep: Int? = null, val light: Int? = null, val rem: Int? = null, val awake: Int? = null,
) {
    val inBed: Int get() = Duration.between(start, end).toMinutes().toInt()

    /** 6.0 C-63: false when the band sent no stages: then "asleep" is the whole time in bed, and the screens say "in bed". */
    val staged: Boolean get() = deep != null || light != null || rem != null || awake != null

    fun line() = listOf(start.epochSecond, end.epochSecond, asleep, deep ?: "", light ?: "", rem ?: "", awake ?: "").joinToString(";")

    companion object {
        fun parse(s: String): Sleep? {
            val p = s.split(';')
            if (p.size < 7) return null
            return try {
                Sleep(
                    Instant.ofEpochSecond(p[0].toLong()), Instant.ofEpochSecond(p[1].toLong()), p[2].toInt(),
                    p[3].toIntOrNull(), p[4].toIntOrNull(), p[5].toIntOrNull(), p[6].toIntOrNull(),
                )
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

/**
 * One local day. Totals and the night's values come from Health Connect; wear, beats, stress and walk numbers are
 * worked out from the day's minutes (null when the day has no minute detail).
 */
data class DayRec(
    val date: LocalDate,
    val steps: Int? = null,
    val distM: Double? = null,
    val kcal: Double? = null,
    val food: Double? = null,
    val climbM: Double? = null,
    val rest: Double? = null,
    val hrv: Double? = null,
    val breath: Double? = null,
    val skin: Double? = null,
    val spo2: Double? = null,
    val vo2: Double? = null,
    val weight: Double? = null,
    /** The main sleep that ended on this day. */
    val night: Sleep? = null,
    val naps: List<Sleep> = emptyList(),
    /** Minutes with a heart rate reading (the band was on). */
    val wear: Int? = null,
    /** Heartbeats estimated from the per-minute heart rate (gaps up to 30 min filled in a straight line). */
    val beats: Long? = null,
    /** F7: awake minutes with the heart 20+ bpm over resting while nothing moved for 5 minutes. */
    val stress: Int? = null,
    /** F31: steps and heartbeats in steady walking (5+ minutes in a row at 90-135 steps a minute). */
    val walkSteps: Int? = null,
    val walkBeats: Int? = null,
    val hrAvg: Int? = null,
    /** 6.0 C-80: the band's own night when [night] carries your corrected times (never written to the file). */
    val bandNight: Sleep? = null,
    /**
     * Round 6 C-126: the closed day's steps with this phone's added after the band's newest synced steps (StepsMerge's total,
     * kept when the day closes; null = the phone added none). The merge itself only spans 14 days, so a day the phone carried
     * over the goal keeps counting in the streak, Records, the steps history and Compare after it leaves the window.
     */
    val merged: Int? = null,
    /**
     * Round 8 P-124: where the phone's part of [merged] began, in minutes from the day's start (DayClock): over 0 = after
     * the band's newest steps that day (the band ran flat or came off to charge, and the phone counted on); 0 = the whole
     * day (no band steps when it was kept). Null = kept by a build before this one (never on their phone: [merged] came in
     * round 6, after 5.1), read as the whole day.
     */
    val mergedFrom: Int? = null,
) {
    /** Round 8 P-124: [merged] is the band's count then the phone's after the band's newest steps that day. */
    val bandThenPhone: Boolean get() = merged != null && (mergedFrom ?: 0) > 0

    /**
     * Round 6 C-126: THE day's steps for every count. Round 7 C-151: on a day the band has steps for, never the phone's
     * whole-day count (a cold start had stored it, and the higher of the two was taken). Round 8 P-124: but a band day
     * keeps its band-then-phone total (7,000 to 18:00 on the band, 5,000 after it on the phone = 12,000 after the band
     * syncs again), the higher of it and the band's count; a day with no band steps keeps the phone's total.
     */
    val stepsAll: Int? get() = when {
        merged == null -> steps
        (steps ?: 0) <= 0 -> merged
        bandThenPhone -> max(steps ?: 0, merged)
        else -> steps
    }

    /**
     * Round 7 C-151: this day without a kept phone whole-day count when the band has steps for it (the same object if
     * none). Round 8 P-124: a band-then-phone total ([bandThenPhone]) stays.
     */
    fun bandDayClean(): DayRec = if ((steps ?: 0) > 0 && merged != null && !bandThenPhone) copy(merged = null, mergedFrom = null) else this

    /**
     * Fills what this day lacks from [o] (the newer read wins where both have a value). Round 5 C-105: a read that has a
     * night brings its own naps as they are (none included): 6.0 joins a split night, so an older line's "nap" that is now
     * the night's second part never comes back; and no kept nap may lie inside the night.
     */
    fun over(o: DayRec?): DayRec = if (o == null) this else DayRec(
        date,
        steps ?: o.steps, distM ?: o.distM, kcal ?: o.kcal, food ?: o.food, climbM ?: o.climbM,
        rest ?: o.rest, hrv ?: o.hrv, breath ?: o.breath, skin ?: o.skin, spo2 ?: o.spo2, vo2 ?: o.vo2, weight ?: o.weight,
        nightOver(night, o.night), napsOver(nightOver(night, o.night), if (night != null) naps else naps.ifEmpty { o.naps }),
        wear ?: o.wear, beats ?: o.beats, stress ?: o.stress, walkSteps ?: o.walkSteps, walkBeats ?: o.walkBeats, hrAvg ?: o.hrAvg,
        merged = merged ?: o.merged, mergedFrom = if (merged != null) mergedFrom else o.mergedFrom,
    )

    /**
     * Round 6 C-133: the newer read's night wins, except that a short night (under 3 h in bed, a doze kept before the main
     * sleep synced) gives way to a longer one that ends later: the main sleep that synced afterwards is the night.
     */
    private fun nightOver(n: Sleep?, o: Sleep?): Sleep? = when {
        n == null -> o
        o == null -> n
        n.inBed < DayMath.LONG_MIN && o.inBed > n.inBed && o.end.isAfter(n.end) -> o
        else -> n
    }

    private fun napsOver(n: Sleep?, l: List<Sleep>): List<Sleep> = if (n == null) l else l.filter { it.end <= n.start || it.start >= n.end }

    fun line(): String {
        fun d(v: Double?) = v?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: ""
        return listOf(
            date.toString(), steps ?: "", d(distM), d(kcal), d(food), d(climbM), d(rest), d(hrv), d(breath), d(skin), d(spo2), d(vo2), d(weight),
            night?.line() ?: "", naps.joinToString("|") { it.line() }, wear ?: "", beats ?: "", stress ?: "", walkSteps ?: "", walkBeats ?: "", hrAvg ?: "",
            merged ?: "", mergedFrom ?: "",
        ).joinToString(",")
    }

    companion object {
        const val HEADER = "date,steps,distM,kcal,food,climbM,rest,hrv,breath,skin,spo2,vo2,weight,night,naps,wear,beats,stress,walkSteps,walkBeats,hrAvg,merged,mergedFrom"

        fun parse(line: String): DayRec? {
            val p = line.split(',')
            if (p.size < 21) return null
            return try {
                fun d(i: Int) = p[i].toDoubleOrNull()
                fun n(i: Int) = p[i].toIntOrNull()
                DayRec(
                    LocalDate.parse(p[0]), n(1), d(2), d(3), d(4), d(5), d(6), d(7), d(8), d(9), d(10), d(11), d(12),
                    p[13].takeIf { it.isNotEmpty() }?.let(Sleep::parse),
                    p[14].split('|').filter { it.isNotEmpty() }.mapNotNull(Sleep::parse),
                    n(15), p[16].toLongOrNull(), n(17), n(18), n(19), n(20),
                    merged = p.getOrNull(21)?.toIntOrNull(), // round 6 C-126 (files before it have 21 columns)
                    mergedFrom = p.getOrNull(22)?.toIntOrNull(), // round 8 P-124 (files before it have 22)
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * A day minute by minute from local midnight: the band's heart rate (mean per minute, 0 = no reading) and steps.
 * 3.4: also the lowest and highest heart rate reading inside each minute ([lo], [hi]; null in files written by 3.1-3.3).
 * 4.1a: and how many heart rate readings each minute holds ([n]; null in older files), so the all-day graph can take
 * the denser of the band's two routes for a minute.
 */
class Minutes(val date: LocalDate, val hr: IntArray, val steps: IntArray, val lo: IntArray? = null, val hi: IntArray? = null, val n: IntArray? = null) {
    val size: Int get() = hr.size
    fun worn(): Int = hr.count { it > 0 }
    fun isEmpty(): Boolean = hr.all { it == 0 } && steps.all { it == 0 }

    /** Format 2: gzip, then size, mean, low and high heart rate (a byte each) and steps (a short); format 3 adds the readings a minute (a byte). */
    fun write(f: File) {
        f.parentFile?.mkdirs()
        // 4.14 Z1: the same bytes, written through SafeIo (encrypted while History encrypted is on)
        val bo = java.io.ByteArrayOutputStream()
        DataOutputStream(java.util.zip.GZIPOutputStream(bo.buffered())).use { o ->
            o.writeInt(if (n != null) 3 else 2) // format
            o.writeInt(size)
            for (v in hr) o.writeByte(v.coerceIn(0, 255))
            for (i in 0 until size) o.writeByte((lo?.get(i) ?: hr[i]).coerceIn(0, 255))
            for (i in 0 until size) o.writeByte((hi?.get(i) ?: hr[i]).coerceIn(0, 255))
            for (v in steps) o.writeShort(v.coerceIn(0, 65_535))
            n?.forEach { o.writeByte(it.coerceIn(0, 255)) }
        }
        SafeIo.writeAtomic(f, bo.toByteArray())
    }

    companion object {
        fun empty(date: LocalDate, zone: ZoneId) = minutesIn(date, zone).let { Minutes(date, IntArray(it), IntArray(it)) }

        /** Minutes in this local day (1,440; 1,380 or 1,500 on a clock-change day). */
        fun minutesIn(date: LocalDate, zone: ZoneId): Int =
            Duration.between(date.atStartOfDay(zone), date.plusDays(1).atStartOfDay(zone)).toMinutes().toInt()

        /** Reads format 1 (3.1-3.3, plain), format 2 (3.4, gzip with the minute's low and high) and format 3 (4.1a, plus readings a minute). */
        fun read(f: File, date: LocalDate): Minutes? = try {
            val raw = java.io.ByteArrayInputStream(SafeIo.read(f) ?: return null) // 4.14 Z1: opened when encrypted
            raw.mark(4)
            val gz = raw.read() == 0x1f && raw.read() == 0x8b
            raw.reset()
            DataInputStream(if (gz) java.util.zip.GZIPInputStream(raw) else raw).use { i ->
                val format = i.readInt()
                if (format !in 1..3) return null
                val n = i.readInt()
                if (n !in 1..1600) return null
                val hr = IntArray(n) { i.readUnsignedByte() }
                val lo = if (format >= 2) IntArray(n) { i.readUnsignedByte() } else null
                val hi = if (format >= 2) IntArray(n) { i.readUnsignedByte() } else null
                val st = IntArray(n) { i.readUnsignedShort() }
                val cnt = if (format == 3) IntArray(n) { i.readUnsignedByte() } else null
                Minutes(date, hr, st, lo, hi, cnt)
            }
        } catch (_: Exception) {
            null
        }

        /**
         * The band's rows for one local day as minutes: heart rate averaged per minute, steps spread over the minutes
         * each record covers (in proportion to the overlap). Rows outside the day are ignored.
         */
        fun of(date: LocalDate, zone: ZoneId, hr: List<HcRow>, steps: List<HcRow>): Minutes {
            val start = date.atStartOfDay(zone).toInstant()
            val n = minutesIn(date, zone)
            val sum = IntArray(n)
            val cnt = IntArray(n)
            val lo = IntArray(n) { 255 }
            val hi = IntArray(n)
            for (r in hr) {
                val i = Duration.between(start, r.start).seconds
                if (i < 0) continue
                val m = (i / 60).toInt()
                if (m < n) {
                    val v = r.value.roundToInt()
                    sum[m] += v; cnt[m]++
                    if (v < lo[m]) lo[m] = v
                    if (v > hi[m]) hi[m] = v
                }
            }
            val st = DoubleArray(n)
            for (r in steps) {
                val s = Duration.between(start, r.start).seconds.toDouble()
                val len = Duration.between(r.start, r.end).seconds.toDouble()
                if (len <= 0) {
                    val m = Math.floor(s / 60).toInt()
                    if (m in 0 until n) st[m] += r.value
                    continue
                }
                var t = maxOf(s, 0.0)
                val e = minOf(s + len, n * 60.0)
                while (t < e) {
                    val m = (t / 60).toInt()
                    val next = minOf((m + 1) * 60.0, e)
                    st[m] += r.value * (next - t) / len
                    t = next
                }
            }
            return Minutes(
                date, IntArray(n) { if (cnt[it] == 0) 0 else (sum[it].toDouble() / cnt[it]).roundToInt() }, IntArray(n) { st[it].roundToInt() },
                IntArray(n) { if (cnt[it] == 0) 0 else lo[it] }, IntArray(n) { if (cnt[it] == 0) 0 else hi[it] }, cnt,
            )
        }
    }
}

/** What a day's minutes say, kept in its summary line. */
data class Derived(val wear: Int, val beats: Long, val stress: Int?, val walkSteps: Int, val walkBeats: Int, val hrAvg: Int?)

object DayMath {
    const val STRESS_OVER_REST = 20
    const val WALK_MIN_SPM = 90
    const val WALK_MAX_SPM = 135
    const val WALK_RUN_MIN = 5
    const val GAP_FILL_MIN = 30

    /** Minute index range [from, to) of [s] inside the local day of [m] ([start] = the instant of index 0; 4.13 V10: the day's start). */
    fun range(m: Minutes, zone: ZoneId, s: Sleep, start: Instant = m.date.atStartOfDay(zone).toInstant()): IntRange? {
        val a = Duration.between(start, s.start).toMinutes().toInt().coerceIn(0, m.size)
        val b = Duration.between(start, s.end).toMinutes().toInt().coerceIn(0, m.size)
        return if (b > a) a until b else null
    }

    /** Asleep minutes of the day (any sleep overlapping it). */
    fun asleepMask(m: Minutes, zone: ZoneId, sleeps: List<Sleep>, start: Instant = m.date.atStartOfDay(zone).toInstant()): BooleanArray {
        val mask = BooleanArray(m.size)
        for (s in sleeps) range(m, zone, s, start)?.forEach { mask[it] = true }
        return mask
    }

    /** Heartbeats from the per-minute heart rate: a gap up to [GAP_FILL_MIN] minutes is filled in a straight line, longer gaps count nothing. */
    fun beats(hr: IntArray, upTo: Int = hr.size): Long {
        var total = 0.0
        var last = -1
        for (i in 0 until upTo.coerceAtMost(hr.size)) {
            val v = hr[i]
            if (v <= 0) continue
            total += v
            if (last >= 0) {
                val gap = i - last - 1
                if (gap in 1..GAP_FILL_MIN) total += (hr[last] + v) / 2.0 * gap
            }
            last = i
        }
        return total.roundToLong()
    }

    /** F7: awake minutes with heart rate [STRESS_OVER_REST]+ over resting and no steps in the 5 minutes around. */
    fun stressMask(m: Minutes, rest: Double, asleep: BooleanArray, upTo: Int = m.size): BooleanArray {
        val out = BooleanArray(m.size)
        val limit = rest + STRESS_OVER_REST
        for (i in 0 until upTo.coerceAtMost(m.size)) {
            val v = m.hr[i]
            if (v <= 0 || asleep[i] || v < limit) continue
            var still = true
            for (j in (i - 2)..(i + 2)) if (j in 0 until m.size && m.steps[j] > 0) { still = false; break }
            if (still) out[i] = true
        }
        return out
    }

    /** F31: minutes in runs of [WALK_RUN_MIN]+ at a steady walking rhythm with a heart rate reading. */
    fun walkMask(m: Minutes): BooleanArray {
        val ok = BooleanArray(m.size) { m.steps[it] in WALK_MIN_SPM..WALK_MAX_SPM && m.hr[it] > 0 }
        val out = BooleanArray(m.size)
        var i = 0
        while (i < m.size) {
            if (!ok[i]) { i++; continue }
            var j = i
            while (j < m.size && ok[j]) j++
            if (j - i >= WALK_RUN_MIN) for (k in i until j) out[k] = true
            i = j
        }
        return out
    }

    fun derive(m: Minutes, rest: Double?, sleeps: List<Sleep>, zone: ZoneId, start: Instant = m.date.atStartOfDay(zone).toInstant()): Derived {
        val asleep = asleepMask(m, zone, sleeps, start)
        val stress = rest?.let { r -> stressMask(m, r, asleep).count { it } }
        val walk = walkMask(m)
        var ws = 0
        var wb = 0
        for (i in 0 until m.size) if (walk[i]) { ws += m.steps[i]; wb += m.hr[i] }
        val worn = m.hr.filter { it > 0 }
        return Derived(worn.size, beats(m.hr), stress, ws, wb, worn.takeIf { it.isNotEmpty() }?.average()?.roundToInt())
    }

    /** 6.0 C-63: sessions less than this apart are one night split by the band (the gap counts as awake). */
    const val JOIN_GAP_MIN = 60

    /** 10 min to 3 h, starting 09:00 to 19:59: a nap, never the night. */
    fun isNap(s: Sleep, zone: ZoneId): Boolean = s.inBed in 10 until 180 && s.start.atZone(zone).hour in 9..19

    /** Round 5 C-121: a nap-hour piece starting at this hour or later is never joined to the night before it. */
    const val JOIN_NAP_BEFORE_H = 12

    /**
     * Round 6 C-132: a night started after midnight takes a nap-hour piece this close to its end as its tail. Round 7: the
     * same gap as any other piece of a night ([JOIN_GAP_MIN]), so one minute around their usual 30 never splits the night.
     */
    const val TAIL_GAP_MIN = JOIN_GAP_MIN

    /** 6.0 C-81: a sleep of 3 h or more in bed: a piece within [JOIN_GAP_MIN] of one is part of that night, never a nap. */
    const val LONG_MIN = 180

    /**
     * 6.0 C-63: the band's sessions with those under [JOIN_GAP_MIN] apart joined into one (start of the first to the end
     * of the last; asleep and stages added; the gap counted as awake). 6.0 C-81: joined first: two naps stay two naps,
     * but a nap-like piece within the gap of a 3 h+ sleep is that night's tail (05:00-10:50 + 11:20-13:30 is one night).
     * 6.0 C-83: overlapping sessions never count a minute twice: asleep and the stage sums are capped at the time in bed.
     */
    fun join(sleeps: List<Sleep>, zone: ZoneId): List<Sleep> {
        val out = ArrayList<Sleep>()
        for (s in sleeps.sortedBy { it.start }) {
            val p = out.lastOrNull()
            val gap = p?.let { Duration.between(it.end, s.start).toMinutes() }
            // round 5 C-81: only two naps stay two; a nap-hour piece next to a short morning sleep is that night's tail
            // (06:30-09:00 + 09:30-12:00 is one night)
            val napOnly = p != null && isNap(s, zone) && isNap(p, zone)
            // round 5 C-121: a nap-hour piece joins a night only in the morning (before [JOIN_NAP_BEFORE_H]): an afternoon
            // nap 30 minutes after a late wake stays a nap
            // round 6 C-132: ... unless the night itself started after midnight (their 05:00 bedtime): then a piece within
            // [TAIL_GAP_MIN] of its end is its tail, whatever the clock says (05:00-11:40 + 12:10-13:30 is one night)
            val tail = p != null && gap != null && gap < TAIL_GAP_MIN && p.inBed >= LONG_MIN && p.start.atZone(zone).hour < JOIN_NAP_BEFORE_H
            val afternoonNap = p != null && isNap(s, zone) && s.start.atZone(zone).hour >= JOIN_NAP_BEFORE_H && !tail
            if (p == null || gap == null || gap >= JOIN_GAP_MIN || napOnly || afternoonNap) { out += s; continue }
            fun add(a: Int?, b: Int?) = if (a != null && b != null) a + b else null
            val end = if (s.end.isAfter(p.end)) s.end else p.end
            val inBed = Duration.between(p.start, end).toMinutes().toInt()
            // round 5 C-83: the minutes of [s] that overlap [p] are counted once: [s]'s asleep, stages and awake keep only
            // its share outside [p] (the band gives sums per session, so the share is in proportion)
            val ov = if (gap < 0) Duration.between(s.start, if (s.end.isBefore(p.end)) s.end else p.end).toMinutes().toInt().coerceAtLeast(0) else 0
            val keep = if (s.inBed <= 0) 0.0 else (s.inBed - ov).coerceAtLeast(0).toDouble() / s.inBed
            fun part(v: Int?) = v?.let { (it * keep).roundToInt() }
            val awake = if (p.awake == null && s.awake == null) null else (p.awake ?: 0) + (part(s.awake) ?: 0) + gap.toInt().coerceAtLeast(0)
            out[out.size - 1] = capped(Sleep(p.start, end, (p.asleep + part(s.asleep)!!).coerceAtMost(inBed), add(p.deep, part(s.deep)), add(p.light, part(s.light)), add(p.rem, part(s.rem)), awake))
        }
        return out
    }

    /**
     * Round 7 C-160: [r]'s kept night joined again with its naps by today's rule ([join]): a nap that is the night's tail
     * becomes part of it (05:00-10:50 + 11:20-13:30 is one 7 h 35 m night, as a read makes it now). Only ever adds to the
     * night; the naps outside it stay. The same object when nothing changes.
     */
    fun rejoined(r: DayRec, zone: ZoneId): DayRec {
        val night = r.night ?: return r
        if (r.naps.isEmpty()) return r
        val n = join(listOf(night) + r.naps, zone).firstOrNull { !it.start.isAfter(night.start) && !it.end.isBefore(night.end) } ?: return r
        if (n.start == night.start && n.end == night.end) return r
        return r.copy(night = n, naps = r.naps.filter { it.end <= n.start || it.start >= n.end })
    }

    /** 6.0 C-83: stage minutes that add up to more than the time in bed (overlapping sessions) scaled down to fit it. */
    fun capped(n: Sleep): Sleep {
        val sum = listOfNotNull(n.deep, n.light, n.rem, n.awake).sum()
        if (sum <= n.inBed || sum == 0) return n
        fun f(v: Int?) = v?.let { (it.toLong() * n.inBed / sum).toInt() }
        return n.copy(deep = f(n.deep), light = f(n.light), rem = f(n.rem), awake = f(n.awake))
    }

    /**
     * Round 7 C-152: a later sleep holds a short night back only when it could itself be the night (not a nap) or it
     * started within this many minutes of the short night's end (back to bed); a 13:00 nap after a 05:00-07:40 night never
     * does.
     */
    const val BACK_TO_BED_MIN = 120L

    /** Round 7 C-152: whether a sleep in [joined] after [n] means the user went back to bed (see [BACK_TO_BED_MIN]). */
    fun sleptSince(n: Sleep, joined: List<Sleep>, zone: ZoneId): Boolean = joined.any { o ->
        o !== n && !o.start.isBefore(n.end) && (isNight(o, zone) || Duration.between(n.end, o.start).toMinutes() < BACK_TO_BED_MIN)
    }

    /**
     * Round 7 C-153: night pieces of one lived day less than this apart are one night, the gap counted as awake (their
     * 05:00-08:00, up 70 min, then 09:10-13:30; a 23:00-02:30, up 75 min, 03:45-07:00). Further apart (a 3 h+ sleep in the
     * afternoon after a 07:00 wake) they stay two, and the longer is the night.
     */
    const val SPLIT_GAP_MIN = 180L

    /** Round 7 C-153: [pieces] (night pieces, oldest first) with those under [SPLIT_GAP_MIN] apart joined, the gap awake. */
    fun joinSplit(pieces: List<Sleep>): List<Sleep> {
        val out = ArrayList<Sleep>()
        for (s in pieces.sortedBy { it.start }) {
            val p = out.lastOrNull()
            val gap = p?.let { Duration.between(it.end, s.start).toMinutes() }
            if (p == null || gap == null || gap < 0 || gap >= SPLIT_GAP_MIN) { out += s; continue }
            out[out.size - 1] = glue(p, s)
        }
        return out
    }

    /** Round 7 C-153: [p] then [s] (starting at or after [p]'s end) as one night: the sleep summed, the gap counted awake. */
    fun glue(p: Sleep, s: Sleep): Sleep {
        fun add(a: Int?, b: Int?) = if (a != null && b != null) a + b else null
        val gap = Duration.between(p.end, s.start).toMinutes().toInt().coerceAtLeast(0)
        val inBed = Duration.between(p.start, s.end).toMinutes().toInt()
        val awake = if (p.awake == null && s.awake == null) null else (p.awake ?: 0) + (s.awake ?: 0) + gap
        return capped(Sleep(p.start, s.end, (p.asleep + s.asleep).coerceAtMost(inBed), add(p.deep, s.deep), add(p.light, s.light), add(p.rem, s.rem), awake))
    }

    /**
     * Round 8 C-152: [nights] with a sleep that started within [BACK_TO_BED_MIN] of a short night's end (under [LONG_MIN] in
     * bed) joined into it, the gap awake: 05:00-07:40, then back to bed 09:30-10:30 is one 05:00-10:30 night, settled as
     * usual (round 7 held the short night all day, as the later piece is a nap by its hours). A 13:00 nap after that
     * night (over 2 h later) and any sleep after a long night stay naps.
     */
    fun backToBed(nights: List<Sleep>, joined: List<Sleep>, zone: ZoneId): List<Sleep> = nights.map { n0 ->
        var n = n0
        while (n.inBed < LONG_MIN) {
            val o = joined.filter {
                isNap(it, zone) && !it.start.isBefore(n.end) && Duration.between(n.end, it.start).toMinutes() < BACK_TO_BED_MIN
            }.minByOrNull { it.start } ?: break
            n = glue(n, o)
        }
        n
    }

    /**
     * Rounds 6 / 7: the night of [date] among [joined] (DayMath.join's sessions) that end there ([ends]): the night pieces
     * joined when they lie under [SPLIT_GAP_MIN] apart (C-153), each settled ([settled], C-152's [sleptSince]); the longest.
     * Round 8 C-175: pieces are cut by the lived day before that join, so with a 04:00 day end their 01:00-03:30, up 70 min,
     * 04:40-11:00 lost its first part (it ends on the day before, which has its own night). A piece of the day before
     * under [SPLIT_GAP_MIN] before this day's first night piece joins it, unless it is that day's own night (the longest
     * there): then it stays there, so no minutes are lost or counted twice and a day's night never moves.
     * Round 8 C-152: then a back-to-bed sleep after a short night joins it ([backToBed]).
     */
    fun pickNight(joined: List<Sleep>, date: LocalDate, zone: ZoneId, now: Instant?, stepsAfter: (Instant) -> Int, ends: (Sleep) -> Boolean): Sleep? {
        val pieces = joinSplit(joined.filter { ends(it) && isNight(it, zone) }).toMutableList()
        val first = pieces.minByOrNull { it.start }
        if (first != null) {
            val before = joinSplit(joined.filter { !ends(it) && DayClock.dayOf(it.end, zone) == date.minusDays(1) && isNight(it, zone) })
            val ownNight = before.maxByOrNull { it.inBed }
            before.filter { it !== ownNight && !it.end.isAfter(first.start) && Duration.between(it.end, first.start).toMinutes() < SPLIT_GAP_MIN }
                .maxByOrNull { it.end }?.let { p -> pieces[pieces.indexOf(first)] = glue(p, first) }
        }
        return backToBed(pieces, joined, zone).filter { settled(it, date, zone, now, stepsAfter, sleptSince(it, joined, zone)) }.maxByOrNull { it.inBed }
    }

    /** 6.0 C-82, round 6 C-133: steps after a short sleep that show the user is up for the day (any 300). */
    const val UP_STEPS = 300

    /** Round 6 C-133: ... over at least this long: still stepping 30 min after the sleep ended (a walk to the kitchen at 01:30
     *  and back to bed is not the day). */
    const val UP_MIN = 30L

    /**
     * 6.0 C-82: a short sleep (under 3 h in bed) becomes [date]'s night only once no longer sleep can still end that day:
     * the day is over at [now] (null = a closed day), or the user has walked [UP_STEPS] since it ended ([stepsAfter]; round 5:
     * within the last [UP_HOURS], so a walk to the kitchen at 01:30 does not settle a 00:30 doze). Before
     * that a 00:30-01:15 doze is not "last night" while the main sleep is still running or not synced.
     */
    fun settled(n: Sleep, date: LocalDate, zone: ZoneId, now: Instant?, stepsAfter: (Instant) -> Int, sleptSince: Boolean = false): Boolean =
        n.inBed >= LONG_MIN || now == null || !now.isBefore(DayClock.startOf(date.plusDays(1), zone)) ||
            // round 6 C-133: up for the day = 30 min after the end, any [UP_STEPS] since it, still stepping 30 min after it, and
            // no sleep started since (a 05:00-07:40 night then a steady walk settles by about 08:20; 1,200 steps at 01:15-01:30
            // then back to bed never does). A later, longer night still replaces it (DayRec.over).
            (!sleptSince && !now.isBefore(n.end.plus(Duration.ofMinutes(UP_MIN))) && stepsAfter(n.end) >= UP_STEPS &&
                stepsAfter(n.end.plus(Duration.ofMinutes(UP_MIN))) > 0)

    /**
     * The main sleep ending on [date] and the naps that started on it (10 min to 3 h, 09:00-20:00). 6.0 C-63: sessions
     * under an hour apart are one night ([join]); the night is the longest sleep ending that day that is not a nap or an
     * evening doze (a short one is a short night, never dropped: it counts in the debt as it was).
     */
    fun nightAndNaps(
        date: LocalDate, zone: ZoneId, sleeps: List<Sleep>, now: Instant? = null, stepsAfter: (Instant) -> Int = { 0 },
    ): Pair<Sleep?, List<Sleep>> {
        // 6.0 C-70: the night belongs to the day its end falls in, by the day's end (DayClock; midnight = the calendar date)
        val joined = join(sleeps, zone)
        // round 7 C-152 / C-153: a later nap no longer holds a short night back; night pieces of the day are one night
        val night = pickNight(joined, date, zone, now, stepsAfter) { DayClock.dayOf(it.end, zone) == date }
        // 6.0 C-81: naps from the joined sessions, so a night's tail is never also a nap
        val naps = joined.filter {
            val z = it.start.atZone(zone)
            it !== night && (night == null || it.end <= night.start || it.start >= night.end) && DayClock.dayOf(it.start, zone) == date &&
                it.inBed in 10 until LONG_MIN && z.hour in 9..19
        }.sortedBy { it.start }
        return night to naps
    }

    /** 6.0 C-63: 3 h or more in bed; or shorter, when it is not a nap and not an evening doze (started 20:00 or later on the day it ended). */
    fun isNight(s: Sleep, zone: ZoneId): Boolean {
        if (s.inBed >= 180) return true
        if (s.inBed < 10 || isNap(s, zone)) return false
        val st = s.start.atZone(zone)
        return !(st.hour >= 20 && st.toLocalDate() == s.end.atZone(zone).toLocalDate())
    }
}

/**
 * The store: days.csv (one summary line a day) and min/<date>.bin (a day's minutes, about 3 KB gzipped). 3.4: kept
 * for as long as the wearer keeps them (no age limit; "delete before" and "delete all" on DATA); at most [CACHE_DAYS]
 * minute days in memory, least recently used dropped first. Pure file work so it is tested off the phone.
 */
class Archive(private val dir: File, private val zone: ZoneId = ZoneId.systemDefault()) {
    companion object {
        const val CACHE_DAYS = 70
        /** Round 6 C-149: the older days the Move streak can walk back (400 days, less the days [BurnMath.MINS_DAYS] holds). */
        const val PEEK_DAYS = 370
        private val NO_FILE = IntArray(0)
    }

    // 4.14 W4: a restore adds days through the archive this process holds (the engine's), found by its folder
    init { SafeLive.add(this, dir) }

    private val days = TreeMap<LocalDate, DayRec>()
    private val mins = object : LinkedHashMap<LocalDate, Minutes>(CACHE_DAYS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, Minutes>?) = size > CACHE_DAYS
    }
    private var loaded = false
    /** Days whose line or minutes changed since the last [takeChanged] (for the rollups and the insight history). */
    private val changed = java.util.TreeSet<LocalDate>()

    private fun daysFile() = File(dir, "days.csv")
    private fun minFile(d: LocalDate) = File(dir, "min/$d.bin")

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        try {
            SafeIo.lines(daysFile())?.drop(1)?.mapNotNull(DayRec::parse)?.forEach { days[it.date] = it }
        } catch (_: Exception) {}
        cleanUp()
    }

    /**
     * Round 7: the store's clean-ups, run at each load. Each is a no-op once done, so the work happens once (the first load
     * of this build) and the file is saved only when a day changed; nothing is noted beside the file, so a store that could
     * not be read (an encrypted file without its key) is left exactly as it was. C-151: the kept band + phone totals
     * written for days the band has steps for are cleared (a cold start had stored the phone's whole-day count there).
     * C-160: every kept night is joined again with its naps by today's rule ([DayMath.rejoined]): a read rebuilds only the
     * last 30 days, so older nights kept the split of the builds before the join (a 2 h jump at the 30-day line).
     */
    private fun cleanUp() {
        var n = 0
        for ((d, r) in days.entries.toList()) {
            val c = DayMath.rejoined(r.bandDayClean(), zone)
            if (c !== r) { days[d] = c; changed += d; n++ }
        }
        if (n > 0) save()
    }

    @Synchronized fun days(): List<DayRec> = days.values.map { nightEdited(it) }

    /** Round 7 C-151: the stored days, loading the file first when nothing has (the Engine's cold start reads them). */
    @Synchronized fun stored(): List<DayRec> { load(); return days() }
    @Synchronized fun day(d: LocalDate): DayRec? = days[d]?.let { nightEdited(it) }

    /** 4.11 Y7: a night whose times you corrected (Go to a day) is read with the corrected times everywhere; the band's own
     *  night stays in the file, and an edit whose band night changed since is not applied ([NightEdits.apply]). */
    private fun nightEdited(r: DayRec): DayRec = NightEdits.edited(r, Out.state.effort.nights[r.date])
    @Synchronized fun first(): LocalDate? = if (days.isEmpty()) null else days.firstKey()

    /** The local days that have a minute file, oldest first. */
    @Synchronized
    fun minuteDays(): List<LocalDate> = File(dir, "min").listFiles()?.mapNotNull { f ->
        if (!f.name.endsWith(".bin")) null else try { LocalDate.parse(f.name.removeSuffix(".bin")) } catch (_: Exception) { null }
    }.orEmpty().sorted()

    @Synchronized
    fun hasMinutes(d: LocalDate): Boolean = mins.containsKey(d) || minFile(d).exists()

    @Synchronized
    fun minutes(d: LocalDate): Minutes? = mins[d] ?: Minutes.read(minFile(d), d)?.also { mins[d] = it }

    /**
     * 6.0 C-119: a minute day without adding it to the cache (the Move streak walking back past the cached days). Round 6
     * C-149: steps only (all the streak reads), kept in [peeked] so a long streak reads each older file once, not on every
     * compute; a day with no file reads null.
     */
    @Synchronized
    fun minutesPeek(d: LocalDate): Minutes? {
        mins[d]?.let { return it }
        val st = peeked[d] ?: (Minutes.read(minFile(d), d)?.steps ?: NO_FILE).also { peeked[d] = it }
        return if (st === NO_FILE) null else Minutes(d, IntArray(st.size), st)
    }

    /** Round 6 C-149: the steps [minutesPeek] read, by day (a write or a delete drops the day). */
    private val peeked = object : LinkedHashMap<LocalDate, IntArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, IntArray>?) = size > PEEK_DAYS
    }

    /** The minute days from [from] to [to] that exist, loaded into memory. */
    @Synchronized
    fun minutesRange(from: LocalDate, to: LocalDate): Map<LocalDate, Minutes> {
        val out = LinkedHashMap<LocalDate, Minutes>()
        var d = from
        while (!d.isAfter(to)) { minutes(d)?.let { out[d] = it }; d = d.plusDays(1) }
        return out
    }

    @Synchronized
    fun putMinutes(m: Minutes, save: Boolean = true) {
        mins[m.date] = m
        peeked.remove(m.date)
        changed += m.date
        if (save) try { m.write(minFile(m.date)) } catch (_: Exception) {}
    }

    /** Puts a day; [fill] = only fill what the stored day lacks (older reads), else the new values win. */
    @Synchronized
    fun put(d: DayRec, fill: Boolean = false) {
        val old = days[d.date]
        val new = if (fill) old?.over(d) ?: d else d.over(old)
        if (new != old) { days[d.date] = new; changed += d.date }
    }

    /**
     * Round 6 C-126: keeps each closed day's band + phone total from the 14-day merge ([phone], StepsMerge.window) where
     * the phone added steps, so it outlives the window (the first run fills every day the window still holds). Days before
     * [today] (round 9: and today's band-then-phone total); a day whose kept total already says the same is left alone. Saves when anything changed; the number kept.
     * Round 7 C-151: never the phone's whole-day count on a day the band has steps for in the store (a cold start had kept
     * it), and one kept before the band's steps arrived is cleared. Round 8 P-124: C-151 dropped every band day's total, so
     * a day the band stopped counting early (7,000 to 18:00, the phone 5,000 after) fell to 7,000 once the band synced
     * again and broke the streak. A band day keeps its total when the phone's part starts after the band's newest steps
     * that day ([DayRec.mergedFrom] over 0); a total kept earlier stays when the window shows the band's alone (synced).
     * Round 9 P-124: [today] too, its band-then-phone total only, kept as it goes. Kept only once the day had closed, it was
     * lost on the common morning: Android ends the closed app overnight, the band syncs the next day before the user opens Air
     * Live, and the cold start's first window (no read yet) and the read's (the band past the day) both show the band's
     * count alone. [DayRec.stepsAll] takes the higher of it and the band's later count, so nothing is counted twice; a
     * whole-day phone count (C-151) and a phone-only today are still never kept today.
     */
    @Synchronized
    fun keepMerged(phone: Map<LocalDate, DaySteps>, today: LocalDate): Int {
        load()
        var n = 0
        for ((d, m) in phone) {
            if (d.isAfter(today)) continue
            val old = days[d]
            val bandDay = (old?.steps ?: 0) > 0 || (m.band ?: 0) > 0
            val total = m.total ?: 0
            val from = m.phoneFrom?.let { ((it - DayClock.startMs(d, zone)) / 60_000L).toInt().coerceAtLeast(0) } ?: 0
            val keep = m.phone > 0 && total > 0 && (!bandDay || from > 0)
            if (d == today && !(keep && bandDay)) continue
            if (keep) {
                if (old?.merged == total && old.mergedFrom == from) continue
                days[d] = old?.copy(merged = total, mergedFrom = from) ?: DayRec(d, merged = total, mergedFrom = from)
                changed += d
                n++
            } else if (old != null && (old.steps ?: 0) > 0) {
                old.bandDayClean().takeIf { it !== old }?.let { days[d] = it; changed += d; n++ }
            }
        }
        if (n > 0) save()
        return n
    }

    /** 4.14 W4: adds the days this archive lacks (a day it has keeps its own line) and saves; the number added. */
    @Synchronized
    fun addMissing(recs: List<DayRec>): Int {
        load()
        val add = SafeRestore.missingDays(days.keys, recs).map { it.bandDayClean() } // round 7 C-151: an older backup's lines too
        for (r in add) { days[r.date] = r; changed += r.date }
        if (add.isNotEmpty()) save()
        return add.size
    }

    /** The days changed since the last call, and forgets them. */
    @Synchronized
    fun takeChanged(): Set<LocalDate> = java.util.TreeSet(changed).also { changed.clear() }

    @Synchronized
    fun save() {
        try {
            dir.mkdirs()
            SafeIo.writeAtomic(daysFile(), (DayRec.HEADER + "\n" + days.values.joinToString("") { it.line() + "\n" }).toByteArray())
        } catch (_: Exception) {}
    }

    /** M10: drops every day before [date] (lines and minutes). */
    @Synchronized
    fun deleteBefore(date: LocalDate) {
        days.headMap(date).keys.toList().forEach { days.remove(it); changed += it }
        mins.keys.filter { it.isBefore(date) }.forEach { mins.remove(it) }
        peeked.clear()
        minuteDays().filter { it.isBefore(date) }.forEach { minFile(it).delete() }
        save()
    }

    /** M10: drops everything the app has kept. */
    @Synchronized
    fun deleteAll() {
        days.keys.forEach { changed += it }
        days.clear()
        mins.clear()
        peeked.clear()
        File(dir, "min").listFiles()?.forEach { it.delete() }
        save()
    }

    /** M10: bytes on disk (day lines + minute files + the files kept beside them). */
    @Synchronized
    fun bytes(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/** 3.1: the app's day lines for the days Health Connect just gave (the 30-day reads plus the sleeps and the minutes kept). */
object DayBuild {
    fun days(
        trends: Map<Kind, List<DayPoint>>, sleeps: List<Sleep>, mins: (LocalDate) -> Minutes?, from: LocalDate, to: LocalDate, zone: ZoneId,
        now: Instant? = null,
    ): List<DayRec> {
        val by = trends.mapValues { (_, l) -> l.associate { it.date to it.value } }
        fun v(k: Kind, d: LocalDate) = by[k]?.get(d)
        val out = ArrayList<DayRec>()
        var d = from
        while (!d.isAfter(to)) {
            // 4.13 V10: the minutes' sums over the day you lived (DayClock; midnight unless the day ends later)
            val m = DayClock.lived(d, zone, mins)?.takeIf { !it.isEmpty() }
            // 6.0 C-82: a short sleep is today's night only once the user is up for the day (steps since it ended)
            val d0 = DayClock.startOf(d, zone)
            val (night, naps) = DayMath.nightAndNaps(d, zone, sleeps, now) { t ->
                val i = Duration.between(d0, t).toMinutes().toInt().coerceAtLeast(0)
                m?.steps?.let { st -> (i until st.size).sumOf { st[it] } } ?: 0
            }
            val rest = v(Kind.RESTING_HR, d)
            val dv = m?.let { DayMath.derive(it, rest, listOfNotNull(night) + naps + sleeps.filter { s -> s.start.atZone(zone).toLocalDate() == d && s.inBed >= 180 }, zone, DayClock.startOf(d, zone)) }
            val r = DayRec(
                d, v(Kind.STEPS, d)?.roundToInt(), v(Kind.DISTANCE, d), v(Kind.TOTAL_KCAL, d), v(Kind.FOOD_KCAL, d), v(Kind.ELEVATION, d),
                rest, v(Kind.HRV, d), v(Kind.BREATHING, d), v(Kind.SKIN_TEMP, d), v(Kind.SPO2, d), v(Kind.VO2MAX, d), v(Kind.WEIGHT, d),
                night, naps, dv?.wear, dv?.beats, dv?.stress, dv?.walkSteps, dv?.walkBeats, dv?.hrAvg,
            )
            if (r != DayRec(d)) out += r
            d = d.plusDays(1)
        }
        return out
    }
}
