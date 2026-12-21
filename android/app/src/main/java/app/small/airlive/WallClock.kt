package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 5.2 row 16 (critic C-50 f): wall-clock times and minute slots that stay right on a clock-change day (23 h or 25 h; travel
 * only from India, which has no summer time). A day's [Minutes] hold the minutes elapsed since that day's midnight (1,380 or
 * 1,500 of them on such a day), so `hour * 60 + minute` reads a minute an hour off after the change; and midnight plus N
 * minutes lands an hour off the wall-clock time N stands for (a 07:00 reminder at 08:00).
 */
object WallClock {
    /**
     * [min] minutes after midnight on the wall clock of [date], as epoch ms ([min] may pass 1440 or go below 0: the next or
     * the day before). A time a spring-forward change skips moves on by the gap (02:30 -> 03:30); a time a fall-back change
     * repeats is its first one.
     */
    fun at(date: LocalDate, min: Int, zone: ZoneId): Long {
        val day = date.plusDays(Math.floorDiv(min, 1440).toLong())
        val m = Math.floorMod(min, 1440)
        return day.atTime(LocalTime.of(m / 60, m % 60)).atZone(zone).toInstant().toEpochMilli()
    }

    /** The slot of the instant [t] in its own local day's [Minutes]: that day and the minutes since its midnight. */
    fun slot(t: Long, zone: ZoneId): Pair<LocalDate, Int> {
        val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        return d to Math.floorDiv(t - d.atStartOfDay(zone).toInstant().toEpochMilli(), 60_000L).toInt()
    }
}
