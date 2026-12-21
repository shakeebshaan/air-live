package app.small.airlive

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/*
 * Air Live 4.13 fork D: V10 your day ends when you say. The hour a day ends (midnight, or 01:00 to 05:00 for late nights)
 * and the seams every day decision goes through: the day an instant belongs to, the instant a day starts, today, the
 * Health Connect day slices (local clock time) and the band's minutes of the day you lived. With [endMin] = 0 every function
 * gives exactly what the midnight code gave before (the older paths call these and stay unchanged).
 *
 * Kept as the Out pref "v10.end" (the outside hub's private preferences, loaded in Out.ensure: the Engine's constructor runs
 * it before the first Health Connect read, so the first day read already has it). Pure: no android.* here.
 */
object DayClock {
    /** The Out pref that keeps the setting (minutes after midnight as text; missing = midnight). */
    const val KEY = "v10.end"

    /** The hours a day may end at: midnight, 01:00, 02:00, 03:00, 04:00, 05:00 (minutes after midnight). */
    val CHOICES: List<Int> = listOf(0, 60, 120, 180, 240, 300)

    /** Minutes after midnight at which a day ends (0 = midnight, 240 = 04:00). */
    @Volatile var endMin: Int = 0

    /** A kept setting's minutes; anything not one of [CHOICES] reads as midnight. */
    fun parse(v: String?): Int = v?.trim()?.toIntOrNull()?.takeIf { it in CHOICES } ?: 0

    /** The day's end the app runs on: the kept setting, or midnight while [Flags.DAY_END] is off (4.15), whatever was kept. */
    fun setting(v: String?): Int = if (Flags.DAY_END) parse(v) else 0

    /** "Midnight", "04:00". */
    fun word(end: Int): String = if (end == 0) "Midnight" else Fmt.clock(end)

    /** The day [t] belongs to: its local date, or the date before while the local clock is before the day's end. */
    fun dayOf(t: Instant, zone: ZoneId, end: Int = endMin): LocalDate {
        val z = t.atZone(zone)
        if (end == 0) return z.toLocalDate()
        return if (z.hour * 60 + z.minute < end) z.toLocalDate().minusDays(1) else z.toLocalDate()
    }

    fun dayOfMs(ms: Long, zone: ZoneId, end: Int = endMin): LocalDate = dayOf(Instant.ofEpochMilli(ms), zone, end)

    /** The instant [date] starts: its local midnight, or the local clock time of the day's end on that date. */
    fun startOf(date: LocalDate, zone: ZoneId, end: Int = endMin): Instant =
        if (end == 0) date.atStartOfDay(zone).toInstant() else date.atTime(end / 60, end % 60).atZone(zone).toInstant()

    /** [startOf] in epoch ms (the heart graph's and the lanes' day start). */
    fun startMs(date: LocalDate, zone: ZoneId, end: Int = endMin): Long = startOf(date, zone, end).toEpochMilli()

    /** Minutes in the day you lived: 1,440, or 1,380 / 1,500 when a clock change falls inside it. [end] 0 = the calendar day's. */
    fun minutesIn(date: LocalDate, zone: ZoneId, end: Int = endMin): Int =
        if (end == 0) Minutes.minutesIn(date, zone) else Duration.between(startOf(date, zone, end), startOf(date.plusDays(1), zone, end)).toMinutes().toInt()

    /** The day the clock is in now (the screens' "today"). */
    fun today(clock: Clock, end: Int = endMin): LocalDate = dayOf(clock.instant(), clock.zone, end)

    /**
     * 5.2 V10 (B10): where the day you lived sits in the two calendar days' arrays, in minutes: [offA] = its start inside
     * [date]'s calendar array, [split] = how many of its minutes come from [date] (the rest from [date] + 1 from index 0),
     * [n] = its length. Minutes counted as time passes (a clock change inside the day moves the split, as the stores keep it).
     */
    class Split(val offA: Int, val split: Int, val n: Int)

    fun split(date: LocalDate, zone: ZoneId, end: Int = endMin): Split {
        val s0 = startOf(date, zone, end)
        val s1 = startOf(date.plusDays(1), zone, end)
        val mid = date.plusDays(1).atStartOfDay(zone).toInstant()
        return Split(
            Duration.between(date.atStartOfDay(zone).toInstant(), s0).toMinutes().toInt(),
            Duration.between(s0, mid).toMinutes().toInt(),
            Duration.between(s0, s1).toMinutes().toInt(),
        )
    }

    /**
     * 5.2 V10 (B10): the live heart store's seconds (a byte each, 0 = none) of the day you lived, joined from the two calendar
     * days' files ([get] gives a calendar day's, index 0 = its local midnight). Null when neither day holds a reading.
     * [end] 0 = [get] ([date]) itself.
     */
    fun livedSecs(date: LocalDate, zone: ZoneId, get: (LocalDate) -> ByteArray?, end: Int = endMin): ByteArray? {
        if (end == 0) return get(date)
        val a = get(date)
        val b = get(date.plusDays(1))
        if (a == null && b == null) return null
        val sp = split(date, zone, end)
        val out = ByteArray(sp.n * 60)
        a?.let { val from = sp.offA * 60; val len = minOf(sp.split * 60, it.size - from); if (len > 0) System.arraycopy(it, from, out, 0, len) }
        b?.let { val len = minOf(out.size - sp.split * 60, it.size); if (len > 0) System.arraycopy(it, 0, out, sp.split * 60, len) }
        return if (out.any { it.toInt() != 0 }) out else null
    }

    /**
     * 5.2 V10 (B10): per-[unit]-minute ints (floors a minute, steps a minute) of the day you lived, joined from two calendar
     * days' arrays; a unit neither day holds reads 0. Null when neither day has an array. [end] 0 = [get] ([date]) itself.
     */
    fun livedInts(date: LocalDate, zone: ZoneId, get: (LocalDate) -> IntArray?, unit: Int = 1, end: Int = endMin): IntArray? {
        if (end == 0) return get(date)
        val a = get(date)
        val b = get(date.plusDays(1))
        if (a == null && b == null) return null
        val sp = split(date, zone, end)
        val cut = sp.split / unit
        return IntArray((sp.n + unit - 1) / unit) { i -> if (i < cut) a?.getOrNull(sp.offA / unit + i) ?: 0 else b?.getOrNull(i - cut) ?: 0 }
    }

    /**
     * 5.2 V10 (B10): per-[unit]-minute floats (calories an hour, HRV per 5 minutes; NaN = none) of the day you lived, joined
     * like [livedInts]. Null when neither day has an array. [end] 0 = [get] ([date]) itself.
     */
    fun livedFloats(date: LocalDate, zone: ZoneId, get: (LocalDate) -> FloatArray?, unit: Int, end: Int = endMin): FloatArray? {
        if (end == 0) return get(date)
        val a = get(date)
        val b = get(date.plusDays(1))
        if (a == null && b == null) return null
        val sp = split(date, zone, end)
        val cut = sp.split / unit
        return FloatArray((sp.n + unit - 1) / unit) { i -> (if (i < cut) a?.getOrNull(sp.offA / unit + i) else b?.getOrNull(i - cut)) ?: Float.NaN }
    }

    /** Health Connect's day slices are local clock times: the start of [date]'s slice (midnight when [end] is 0). */
    fun startLocal(date: LocalDate, end: Int = endMin): LocalDateTime = date.atStartOfDay().plusMinutes(end.toLong())

    /**
     * A moment moved back by the day's end on the local clock, so that splitting at local midnights splits at the day's end
     * (the screen-on spans of the phone, cut into days by a midnight splitter). [end] 0 = [ms] itself.
     */
    fun shiftMs(ms: Long, zone: ZoneId, end: Int = endMin): Long =
        if (end == 0) ms else Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().minusMinutes(end.toLong()).atZone(zone).toInstant().toEpochMilli()

    /**
     * The band's minutes of the day you lived: from [startOf] ([date]) to [startOf] ([date] + 1), joined from the two calendar
     * days' minutes ([get] gives a calendar day's, index 0 = its local midnight). Index 0 of the result is [startOf] ([date]);
     * a minute neither day holds reads 0 (no reading). [end] 0 = [get] ([date]) itself, unchanged.
     */
    fun lived(date: LocalDate, zone: ZoneId, get: (LocalDate) -> Minutes?, end: Int = endMin): Minutes? {
        if (end == 0) return get(date)
        val a = get(date)
        val b = get(date.plusDays(1))
        if (a == null && b == null) return null
        // where the lived day starts inside [date]'s minutes, and how many of its minutes come from [date]
        val sp = split(date, zone, end)
        val n = sp.n
        val offA = sp.offA
        val split = sp.split
        fun pick(i: Int, of: (Minutes) -> IntArray?): Int =
            if (i < split) a?.let { of(it) }?.getOrNull(offA + i) ?: 0 else b?.let { of(it) }?.getOrNull(i - split) ?: 0
        val withLo = listOfNotNull(a, b).all { it.lo != null && it.hi != null }
        val withN = listOfNotNull(a, b).all { it.n != null }
        return Minutes(
            date, IntArray(n) { pick(it) { m -> m.hr } }, IntArray(n) { pick(it) { m -> m.steps } },
            if (withLo) IntArray(n) { pick(it) { m -> m.lo } } else null,
            if (withLo) IntArray(n) { pick(it) { m -> m.hi } } else null,
            if (withN) IntArray(n) { pick(it) { m -> m.n } } else null,
        )
    }

    /**
     * 5.2 V10 (B11): the day you lived counted from [date]'s local midnight, for the counts that think in clock minutes (Catch
     * up's curves, the day games, the fat-loss day, today's stress, heartbeats and wear): index i = i minutes after [date]'s
     * midnight, so a minute index still reads as its clock time ([Fmt.clock] wraps past 24:00). The minutes before the day's
     * end belong to the day before and read 0; the day runs on past 24:00 to the next day's end (to 28:00 with 04:00 set).
     * [end] 0 = [get] ([date]) itself, unchanged.
     */
    fun padded(date: LocalDate, zone: ZoneId, get: (LocalDate) -> Minutes?, end: Int = endMin): Minutes? {
        if (end == 0) return get(date)
        val l = lived(date, zone, get, end) ?: return null
        val off = split(date, zone, end).offA
        fun pad(a: IntArray?): IntArray? = a?.let { IntArray(off + it.size).also { o -> System.arraycopy(it, 0, o, off, it.size) } }
        return Minutes(date, pad(l.hr)!!, pad(l.steps)!!, pad(l.lo), pad(l.hi), pad(l.n))
    }

    /**
     * 5.2 V10 (B12): where the day you lived starts in [padded]'s minutes ([date]'s midnight to its start: the day's end, or
     * an hour more or less on a clock-change night); 0 with midnight. The band's blocks ([BandDay.stepBins]) start at / 10.
     */
    fun padOff(date: LocalDate, zone: ZoneId, end: Int = endMin): Int = if (end == 0) 0 else split(date, zone, end).offA

    /**
     * 5.2 V10 (B12): [padded]'s index of clock hour [h] (0 to 23) in the day you lived, in minutes: the hours before the
     * day's end are the night after (index past 24:00). [end] 0 = h * 60.
     */
    fun padHour(h: Int, end: Int = endMin): Int = if (h * 60 < end) h * 60 + 1440 else h * 60

    /** [padded]'s length: [date]'s midnight to the next day's end (the calendar day's minutes with midnight). */
    fun paddedMinutes(date: LocalDate, zone: ZoneId, end: Int = endMin): Int =
        if (end == 0) Minutes.minutesIn(date, zone) else split(date, zone, end).let { it.offA + it.n }

    /** [padded] for each of [dates] that has minutes ([end] 0 = the stored days). */
    fun paddedAll(dates: Iterable<LocalDate>, zone: ZoneId, get: (LocalDate) -> Minutes?, end: Int = endMin): Map<LocalDate, Minutes> {
        val out = LinkedHashMap<LocalDate, Minutes>()
        for (d in dates) padded(d, zone, get, end)?.let { out[d] = it }
        return out
    }

    /** 5.2 V10 (B11): an array indexed from the day's end ([HeartDay.bpm]) moved to [padded]'s index (minutes from [date]'s midnight); [fill] before. */
    fun padInts(a: IntArray, date: LocalDate, zone: ZoneId, end: Int = endMin, fill: Int = 0): IntArray {
        if (end == 0) return a
        val off = split(date, zone, end).offA
        return IntArray(off + a.size) { if (it < off) fill else a[it - off] }
    }

    /** 5.2 V10 (B11): the clock minute (0 to 1,439) of minute [i] of the day you lived (index 0 = the day's end). */
    fun clockMin(i: Int, end: Int = endMin): Int = Math.floorMod(end + i, 1440)

    /** 5.2 V10 (B11): the hour of the day you lived that clock hour [h] falls in (0 = the day's end hour). */
    fun livedHour(h: Int, end: Int = endMin): Int = Math.floorMod(h - end / 60, 24)

    /**
     * 5.2 V10 (B11): epoch ms of clock minute [m] (0 to 1,439, as a meal time is set) on the day you lived [d]: a clock time
     * before the day's end falls on the next date (01:00 with 04:00 set = the night after [d]). [end] 0 = [d]'s midnight + [m].
     */
    fun clockOn(d: LocalDate, m: Int, zone: ZoneId, end: Int = endMin): Long =
        (if (end != 0 && m < end) d.plusDays(1) else d).atStartOfDay(zone).toInstant().toEpochMilli() + m * 60_000L

    /** 5.2 V10 (B11): "midnight to midnight", or "04:00 to 04:00" with 04:00 set (the span a day's ridge or line covers). */
    fun spanWords(end: Int = endMin): String = if (end == 0) "midnight to midnight" else "${Fmt.clock(end)} to ${Fmt.clock(end)}"

    /**
     * What the setting changes and what stays on midnight, said on the setting itself (true to the build: each item is a
     * seam routed through this object; the rest is named as staying midnight to midnight).
     */
    const val FOLLOWS = "Steps, distance, calories and floors, stress minutes, heartbeats and time worn on each day and today so far, " +
        "the 10-minute step blocks (the skyline and when the goal was passed too), screen time and pick-ups, your quick-log taps, " +
        "the heart graph's day (its hours, lanes and heat map), Catch up, the day games, the fat-loss cards and which day Today " +
        "shows follow it. Sleep stays the night that ended on the day."
    // 5.2 B10 moved the heart graph to the day's end, B11 today's minute counts and the fat-loss day, B12 the band's 10-minute
    // blocks; what is left is read by the hour of the clock on purpose (an hour's usual is the same hour on every day)
    const val STAYS = "The hour-of-day views (body clock, week grid, two days side by side) stay midnight to midnight: they set " +
        "each clock hour against the same hour on other days."
    const val WHEN = "From now on: the last 30 days are worked out again from your band's data; older kept days keep the hours " +
        "they were read with."
}
