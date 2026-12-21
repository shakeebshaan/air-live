package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId

/*
 * Critic round 7, C-151: the store path of the phone's steps (the 14-day merge and the closed days' kept totals), as the
 * Engine runs it on opening and after each read, without Android so a page test can run it from a cold start.
 */
internal object PhoneDaysStore {
    /**
     * The last 14 days' steps, the band's then the phone's (StepsMerge.window), for state [s] (today's band steps and the
     * end of the band's newest steps record) and the counter readings [samples], [today] the day you live. C-151: the band's
     * days come from the store ([archive]), never from the insights: on a cold start those are not worked out yet, and every
     * past day then read as phone-only (the phone's count from midnight).
     */
    fun window(s: UiState, archive: Archive, samples: List<CounterSample>, today: LocalDate, zone: ZoneId, now: Long): Map<LocalDate, DaySteps> =
        StepsMerge.window(archive.stored(), s.history?.steps?.toInt(), s.history?.stepsNewest?.toEpochMilli(), samples, today, zone, now)

    /** The closed days' totals kept in the store (Archive.keepMerged); the number written. */
    fun keep(archive: Archive, window: Map<LocalDate, DaySteps>, today: LocalDate): Int = archive.keepMerged(window, today)
}
