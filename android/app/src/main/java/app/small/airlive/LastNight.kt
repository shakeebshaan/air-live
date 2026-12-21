package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId

/**
 * 6.0 row 2 (critic round 3, C-61): ONE "last night" for the Sleep tab and the Today board. Last night = the band's main
 * sleep (the longest of 3 h or more in bed) that ended on the day shown, by the day's end (DayClock.dayOf of its end; the
 * calendar date while the day ends at midnight). Before that night has synced both tabs say "Last night not synced yet";
 * the Sleep tab may then show the newest older night (the one that ended the day before), always named as its own night
 * ("showing Tue night"), never as last night. Today never shows an older night's numbers.
 */
internal object LastNight {
    /** [night] = the night that ended on the day shown (null before it has synced); [older] = the night before it, only when [night] is null. */
    class Pick(val night: SlNight?, val older: SlNight?)

    const val NOT_SYNCED = "Last night not synced yet"
    /** The Today board's line while last night has not synced (the Health Connect read itself is today's). */
    const val TODAY_WAIT = "Not synced yet. Your night shows here once the band syncs it."
    /** A past day whose night the band never shared. */
    const val NONE_THAT_DAY = "No night from your band that day."

    /**
     * [day] = the band's day the page reads (today's read, or the open past day's record), [year] = the app's day lines,
     * [today] = the day shown (DayClock). The band's day first (it carries the night's stages), else the day line.
     */
    fun pick(day: BandDay?, year: List<DayRec>, today: LocalDate, zone: ZoneId, edits: Map<LocalDate, NightEdit> = emptyMap()): Pick {
        // 6.0 C-63: a night whose times you corrected reads with the corrected times here too, as the day lines (debt,
        // score, Trends) already do (Archive.nightEdited), so the board and the Last night screen never keep the band's
        // round 5 P-77: the band's night carries that date's kept day line, so its vitals (HRV, breathing, skin temperature)
        // are the ones Readiness reads (the day line first, the fresh read only where the line has none)
        val band = fromDay(day, zone)?.let { b -> year.lastOrNull { it.date == b.date }?.let { r -> SlNight(b.date, b.sleep, b.stages, r, b.older) } ?: b }?.let { b ->
            val e = edits[b.date] ?: return@let b
            val x = NightEdits.apply(b.sleep, e, null)
            if (!x.edited) b else SlNight(b.date, x.sleep, b.stages.filter { it.end.isAfter(x.sleep.start) && it.start.isBefore(x.sleep.end) }, b.rec, b.older)
        }
        fun line(d: LocalDate): SlNight? = year.lastOrNull { it.date == d && it.night != null }?.let { SlNight(it.date, it.night!!, emptyList(), it) }
        val night = band?.takeIf { it.date == today } ?: line(today)
        if (night != null) return Pick(night, null)
        val y = today.minusDays(1)
        val older = (band?.takeIf { it.date == y } ?: line(y))?.let { SlNight(it.date, it.sleep, it.stages, it.rec, older = true) }
        return Pick(null, older)
    }

    /** The night in a band's day, dated by the day its end belongs to (DayClock), with its stages and that day's line. */
    private fun fromDay(b: BandDay?, zone: ZoneId): SlNight? {
        if (b?.sleepMin == null || b.sleepStart == null || b.sleepEnd == null) return null
        val d = DayClock.dayOf(b.sleepEnd, zone)
        return SlNight(
            d, Sleep(b.sleepStart, b.sleepEnd, b.sleepMin, b.deepMin, b.lightMin, b.remMin, b.awakeMin),
            b.stages.filter { it.end.isAfter(b.sleepStart) && it.start.isBefore(b.sleepEnd) }, null,
        )
    }

    /** "Tue night": the night that ended on [d] (it began the evening before). */
    fun name(d: LocalDate): String = Fmt.weekday(d.minusDays(1)) + " night"

    /**
     * Round 6 C-149: [n]'s own name, with the day word its span uses ([slSpan]): a main sleep that began at 06:00 or later
     * on the day it ended ("Wed 06:30 to 14:00") is "Wed sleep", never "Tue night"; any other is [name] of its date.
     */
    fun name(n: SlNight, zone: ZoneId = ZoneId.systemDefault()): String {
        val st = n.sleep.start.atZone(zone)
        return if (st.toLocalDate() == n.sleep.end.atZone(zone).toLocalDate() && st.hour >= 6) Fmt.weekday(st.toLocalDate()) + " sleep" else name(n.date)
    }

    /** Round 5 C-121: a short sleep has synced but waits until the user is up, so it is never called "not synced". */
    const val HELD = "Last night: a short sleep so far"
    const val HELD_WAIT = "A short sleep has synced. It counts as last night once you are up and about, or when the day ends."

    /** "Last night not synced yet · showing Tue night" ([held]: "Last night: a short sleep so far · showing Tue night"). */
    fun showing(n: SlNight, held: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): String = "${if (held) HELD else NOT_SYNCED} · showing ${name(n, zone)}"
}

/**
 * 6.0 row 2 (critic round 3, C-70): the day cuts that used to fall at midnight while the day ends later. Pure; with the
 * day ending at midnight every function gives what the midnight code gave.
 */
internal object DayCut {
    /**
     * Heart now's "today by the hour" over the day you lived: [mins] = the day's minutes from its start (index 0 =
     * DayClock.startOf), hour k = minutes k*60 until (k+1)*60; [label] k = the clock hour it starts at.
     */
    fun livedHours(mins: List<Int?>, end: Int = DayClock.endMin): List<List<Int>> =
        (0..23).map { k -> mins.subList((k * 60).coerceAtMost(mins.size), ((k + 1) * 60).coerceAtMost(mins.size)).filterNotNull() }

    /** The clock hour (0 to 23) hour [k] of the day you lived starts at. */
    fun clockHour(k: Int, end: Int = DayClock.endMin): Int = Math.floorMod(end / 60 + k, 24)

    /** The band's per-minute list counted from [date]'s midnight (BandDay.hrMin, 5.2 B12) moved to the day's start (index 0 = DayClock.startOf). */
    fun fromStart(padded: List<Int?>, date: LocalDate, zone: ZoneId, end: Int = DayClock.endMin): List<Int?> {
        val off = DayClock.padOff(date, zone, end)
        return if (off <= 0) padded else padded.drop(off)
    }
}
