package app.small.airlive

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TreeMap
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
) {
    /** Fills what this day lacks from [o] (the newer read wins where both have a value). */
    fun over(o: DayRec?): DayRec = if (o == null) this else DayRec(
        date,
        steps ?: o.steps, distM ?: o.distM, kcal ?: o.kcal, food ?: o.food, climbM ?: o.climbM,
        rest ?: o.rest, hrv ?: o.hrv, breath ?: o.breath, skin ?: o.skin, spo2 ?: o.spo2, vo2 ?: o.vo2, weight ?: o.weight,
        night ?: o.night, naps.ifEmpty { o.naps },
        wear ?: o.wear, beats ?: o.beats, stress ?: o.stress, walkSteps ?: o.walkSteps, walkBeats ?: o.walkBeats, hrAvg ?: o.hrAvg,
    )

    fun line(): String {
        fun d(v: Double?) = v?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: ""
        return listOf(
            date.toString(), steps ?: "", d(distM), d(kcal), d(food), d(climbM), d(rest), d(hrv), d(breath), d(skin), d(spo2), d(vo2), d(weight),
            night?.line() ?: "", naps.joinToString("|") { it.line() }, wear ?: "", beats ?: "", stress ?: "", walkSteps ?: "", walkBeats ?: "", hrAvg ?: "",
        ).joinToString(",")
    }

    companion object {
        const val HEADER = "date,steps,distM,kcal,food,climbM,rest,hrv,breath,skin,spo2,vo2,weight,night,naps,wear,beats,stress,walkSteps,walkBeats,hrAvg"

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
 */
class Minutes(val date: LocalDate, val hr: IntArray, val steps: IntArray, val lo: IntArray? = null, val hi: IntArray? = null) {
    val size: Int get() = hr.size
    fun worn(): Int = hr.count { it > 0 }
    fun isEmpty(): Boolean = hr.all { it == 0 } && steps.all { it == 0 }

    /** Format 2: gzip, then size, mean, low and high heart rate (a byte each) and steps (a short). */
    fun write(f: File) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        DataOutputStream(java.util.zip.GZIPOutputStream(tmp.outputStream().buffered())).use { o ->
            o.writeInt(2) // format
            o.writeInt(size)
            for (v in hr) o.writeByte(v.coerceIn(0, 255))
            for (i in 0 until size) o.writeByte((lo?.get(i) ?: hr[i]).coerceIn(0, 255))
            for (i in 0 until size) o.writeByte((hi?.get(i) ?: hr[i]).coerceIn(0, 255))
            for (v in steps) o.writeShort(v.coerceIn(0, 65_535))
        }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        fun empty(date: LocalDate, zone: ZoneId) = minutesIn(date, zone).let { Minutes(date, IntArray(it), IntArray(it)) }

        /** Minutes in this local day (1,440; 1,380 or 1,500 on a clock-change day). */
        fun minutesIn(date: LocalDate, zone: ZoneId): Int =
            Duration.between(date.atStartOfDay(zone), date.plusDays(1).atStartOfDay(zone)).toMinutes().toInt()

        /** Reads format 1 (3.1-3.3, plain) and format 2 (3.4, gzip with the minute's low and high). */
        fun read(f: File, date: LocalDate): Minutes? = try {
            val raw = f.inputStream().buffered()
            raw.mark(4)
            val gz = raw.read() == 0x1f && raw.read() == 0x8b
            raw.reset()
            DataInputStream(if (gz) java.util.zip.GZIPInputStream(raw) else raw).use { i ->
                val format = i.readInt()
                if (format != 1 && format != 2) return null
                val n = i.readInt()
                if (n !in 1..1600) return null
                val hr = IntArray(n) { i.readUnsignedByte() }
                val lo = if (format == 2) IntArray(n) { i.readUnsignedByte() } else null
                val hi = if (format == 2) IntArray(n) { i.readUnsignedByte() } else null
                val st = IntArray(n) { i.readUnsignedShort() }
                Minutes(date, hr, st, lo, hi)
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
                IntArray(n) { if (cnt[it] == 0) 0 else lo[it] }, IntArray(n) { if (cnt[it] == 0) 0 else hi[it] },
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

    /** Minute index range [from, to) of [s] inside the local day of [m]. */
    fun range(m: Minutes, zone: ZoneId, s: Sleep): IntRange? {
        val start = m.date.atStartOfDay(zone).toInstant()
        val a = Duration.between(start, s.start).toMinutes().toInt().coerceIn(0, m.size)
        val b = Duration.between(start, s.end).toMinutes().toInt().coerceIn(0, m.size)
        return if (b > a) a until b else null
    }

    /** Asleep minutes of the day (any sleep overlapping it). */
    fun asleepMask(m: Minutes, zone: ZoneId, sleeps: List<Sleep>): BooleanArray {
        val mask = BooleanArray(m.size)
        for (s in sleeps) range(m, zone, s)?.forEach { mask[it] = true }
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

    fun derive(m: Minutes, rest: Double?, sleeps: List<Sleep>, zone: ZoneId): Derived {
        val asleep = asleepMask(m, zone, sleeps)
        val stress = rest?.let { r -> stressMask(m, r, asleep).count { it } }
        val walk = walkMask(m)
        var ws = 0
        var wb = 0
        for (i in 0 until m.size) if (walk[i]) { ws += m.steps[i]; wb += m.hr[i] }
        val worn = m.hr.filter { it > 0 }
        return Derived(worn.size, beats(m.hr), stress, ws, wb, worn.takeIf { it.isNotEmpty() }?.average()?.roundToInt())
    }

    /** The main sleep ending on [date] (the longest, 3 h or more) and the naps that started on it (10 min to 3 h, 09:00-20:00). */
    fun nightAndNaps(date: LocalDate, zone: ZoneId, sleeps: List<Sleep>): Pair<Sleep?, List<Sleep>> {
        val night = sleeps.filter { it.end.atZone(zone).toLocalDate() == date && it.inBed >= 180 }.maxByOrNull { it.inBed }
        val naps = sleeps.filter {
            val z = it.start.atZone(zone)
            z.toLocalDate() == date && it.inBed in 10 until 180 && z.hour in 9..19
        }.sortedBy { it.start }
        return night to naps
    }
}

/**
 * The store: days.csv (one summary line a day) and min/<date>.bin (a day's minutes, about 3 KB gzipped). 3.4: kept
 * for as long as the wearer keeps them (no age limit; "delete before" and "delete all" on DATA); at most [CACHE_DAYS]
 * minute days in memory, least recently used dropped first. Pure file work so it is tested off the phone.
 */
class Archive(private val dir: File) {
    companion object {
        const val CACHE_DAYS = 70
    }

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
            daysFile().takeIf { it.exists() }?.readLines()?.drop(1)?.mapNotNull(DayRec::parse)?.forEach { days[it.date] = it }
        } catch (_: Exception) {}
    }

    @Synchronized fun days(): List<DayRec> = days.values.toList()
    @Synchronized fun day(d: LocalDate): DayRec? = days[d]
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

    /** The days changed since the last call, and forgets them. */
    @Synchronized
    fun takeChanged(): Set<LocalDate> = java.util.TreeSet(changed).also { changed.clear() }

    @Synchronized
    fun save() {
        try {
            dir.mkdirs()
            val tmp = File(dir, "days.csv.tmp")
            tmp.writeText(DayRec.HEADER + "\n" + days.values.joinToString("") { it.line() + "\n" })
            if (!tmp.renameTo(daysFile())) { daysFile().delete(); tmp.renameTo(daysFile()) }
        } catch (_: Exception) {}
    }

    /** M10: drops every day before [date] (lines and minutes). */
    @Synchronized
    fun deleteBefore(date: LocalDate) {
        days.headMap(date).keys.toList().forEach { days.remove(it); changed += it }
        mins.keys.filter { it.isBefore(date) }.forEach { mins.remove(it) }
        minuteDays().filter { it.isBefore(date) }.forEach { minFile(it).delete() }
        save()
    }

    /** M10: drops everything the app has kept. */
    @Synchronized
    fun deleteAll() {
        days.keys.forEach { changed += it }
        days.clear()
        mins.clear()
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
    ): List<DayRec> {
        val by = trends.mapValues { (_, l) -> l.associate { it.date to it.value } }
        fun v(k: Kind, d: LocalDate) = by[k]?.get(d)
        val out = ArrayList<DayRec>()
        var d = from
        while (!d.isAfter(to)) {
            val (night, naps) = DayMath.nightAndNaps(d, zone, sleeps)
            val rest = v(Kind.RESTING_HR, d)
            val m = mins(d)?.takeIf { !it.isEmpty() }
            val dv = m?.let { DayMath.derive(it, rest, listOfNotNull(night) + naps + sleeps.filter { s -> s.start.atZone(zone).toLocalDate() == d && s.inBed >= 180 }, zone) }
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
