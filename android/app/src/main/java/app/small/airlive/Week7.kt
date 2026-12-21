package app.small.airlive

import java.time.LocalDate

/**
 * 6.0 (C-55, C-64): "the last 7 days" as one rule for every page: the 7 FINISHED days. While [ref] is the open day (today,
 * not over yet) they end the day before it and [ref] stands apart as "so far", never in a sum, an average, a best or a
 * worst; a past day on view is over, so its 7 end on it.
 */
object Week7 {
    const val N = 7

    /** The 7 finished days, oldest first. */
    fun days(ref: LocalDate, open: Boolean): List<LocalDate> {
        val end = if (open) ref.minusDays(1) else ref
        return (N - 1 downTo 0).map { end.minusDays(it.toLong()) }
    }

    /** The 7 days before [days] (what they are set against). */
    fun before(ref: LocalDate, open: Boolean): List<LocalDate> = days(ref, open).map { it.minusDays(N.toLong()) }

    /** The open day that stands apart as "so far", or null when [ref] is over. */
    fun soFar(ref: LocalDate, open: Boolean): LocalDate? = ref.takeIf { open }

    /** The day a number that adds up through the day (steps, distance, kcal) is still growing on: today, unless a past day is on view. */
    fun openDay(key: String, today: LocalDate, pastView: Boolean): LocalDate? = today.takeIf { key in Metrics.GROWS && !pastView }
}
