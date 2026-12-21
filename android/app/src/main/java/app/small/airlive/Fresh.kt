package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 6.0 row 1 (critic round 3, C-53): the Health Connect numbers a page shows are dated and never frozen.
 * - A read made on an earlier day never stands as today's (after midnight, or the day's end, until today's first read
 *   lands the board says "Not read yet today").
 * - One Health Connect type that fails (a rate limit, a busy service) does not fail the whole read: the others land, the
 *   failed type keeps its last good rows of the same day, and the page says which numbers are older.
 * - A read that fails as a whole keeps the older numbers with their time and tries again while Air Live is on screen
 *   (30 s, 2 min, then every 5 min; never in the background).
 * - The steps merged with the phone's never outlive the band's count they were made from.
 */
internal object HcFresh {
    /** The longest one Health Connect read may take before it counts as failed (C-69: a hung call stopped every later read). */
    const val READ_MS = 60_000L

    /** [d] was read on [today] (the day you are living, DayClock). */
    fun readToday(d: BandDay?, today: LocalDate, zone: ZoneId): Boolean = d != null && DayClock.dayOf(d.readAt, zone) == today

    /** The band's day for a page: on a past view that day's own record (none = null, never today's); else the newest read, only when it is today's. */
    fun day(s: UiState, today: LocalDate, zone: ZoneId): BandDay? =
        if (s.past) s.hist.past?.day else s.history?.takeIf { readToday(it, today, zone) }

    /** The wait between tries after [fails] failed reads in a row: 30 s, 2 min, then 5 min. */
    fun retryMs(fails: Int): Long = when {
        fails <= 1 -> 30_000L
        fails == 2 -> 120_000L
        else -> 300_000L
    }

    /** Today's merged steps, unless they were made from an older band count than [day]'s (then the band's own count shows). */
    fun merged(day: BandDay?, m: DaySteps?): DaySteps? {
        if (m == null) return null
        val band = day?.steps ?: return m
        return if (m.band != null && m.band.toLong() != band) null else m
    }

    /**
     * "14:05" for a read today, "Tue 23:50" for one on another day. Round 4 C-100: the weekday is the calendar day of the
     * clock time (with a 04:00 day end a read at Fri 01:30 is "Fri 01:30", never "Thu 01:30").
     */
    fun at(t: Instant, today: LocalDate, zone: ZoneId): String {
        val z = t.atZone(zone)
        val clock = Fmt.clock(z.hour * 60 + z.minute)
        return if (DayClock.dayOf(t, zone) == today) clock else Fmt.weekday(z.toLocalDate()) + " " + clock
    }

    /**
     * The board's notice while today has no read yet ([day] null on today's view), or null when there is one: the read that
     * failed, the older read that is not today's, or the first read still running.
     */
    fun wait(hc: HcState, history: BandDay?, today: LocalDate, zone: ZoneId): Pair<String, String>? = when {
        readToday(history, today, zone) -> null
        hc == HcState.ERROR -> "No data" to ("Couldn't read Health Connect" + (history?.let { " · last read ${at(it.readAt, today, zone)}" } ?: "") + ".")
        history != null -> "Not read yet today" to "Reading today's numbers from Health Connect (last read ${at(history.readAt, today, zone)})."
        hc == HcState.UNKNOWN || hc == HcState.READING || hc == HcState.READY -> "Reading" to "Reading Health Connect…"
        else -> null
    }

    /**
     * The line under the board when today's numbers show but the last read failed ("Couldn't read Health Connect · showing
     * 14:05") or part of it did ("Part of Health Connect didn't answer · steps from 14:05"); null otherwise.
     */
    fun line(hc: HcState, history: BandDay?, partial: HcPartial?, today: LocalDate, zone: ZoneId): String? {
        if (!readToday(history, today, zone)) return null
        return when {
            hc == HcState.ERROR -> "Couldn't read Health Connect · showing ${at(history!!.readAt, today, zone)}"
            partial != null && partial.kinds.isNotEmpty() -> "Part of Health Connect didn't answer · " +
                (partial.since?.let { "${partial.words()} from ${at(it, today, zone)}" } ?: "${partial.words()} not read") + " · trying again"
            else -> null
        }
    }
}

/**
 * The Health Connect types the last read could not read (not a refused permission: a failure), and the time of the oldest
 * rows kept for them from an earlier read today (null = none kept: those numbers are missing until the next read).
 */
data class HcPartial(val kinds: Set<Kind>, val since: Instant?) {
    /** "steps", "steps and heart rate", "3 types". */
    fun words(): String {
        val n = kinds.map { it.name.lowercase().replace('_', ' ') }.sorted()
        return when (n.size) {
            1 -> n[0]
            2 -> "${n[0]} and ${n[1]}"
            else -> "${n.size} types"
        }
    }
}

/** What one read of every type gave: the rows (fresh, and kept ones for failed types), refused types, failed types and when each kept set was read. */
class TypeRead(val rows: List<HcRow>, val notAllowed: Set<Kind>, val failed: Set<Kind>, val kept: Map<Kind, Instant>) {
    val partial: HcPartial? get() = if (failed.isEmpty()) null else HcPartial(failed, kept.values.minOrNull())
}

/**
 * C-53 (b): reads Health Connect type by type. A SecurityException = that type not allowed; a cancellation (the 60 s
 * timeout) goes up; any other failure keeps the type's last good rows when they were read the same day (DayClock) and the
 * read goes on. Only when no type read at all and one failed does the whole read fail (the error goes up).
 */
class KindCache {
    private val good = HashMap<Kind, Pair<Instant, List<HcRow>>>()

    suspend fun read(kinds: List<Kind>, now: Instant, zone: ZoneId, fetch: suspend (Kind) -> List<HcRow>): TypeRead {
        val rows = ArrayList<HcRow>()
        val notAllowed = HashSet<Kind>()
        val failed = HashSet<Kind>()
        val kept = HashMap<Kind, Instant>()
        var ok = 0
        var last: Exception? = null
        val today = DayClock.dayOf(now, zone)
        for (k in kinds) {
            try {
                val r = fetch(k)
                rows += r
                good[k] = now to r
                ok++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: SecurityException) {
                notAllowed += k
            } catch (e: Exception) {
                last = e
                failed += k
                good[k]?.takeIf { DayClock.dayOf(it.first, zone) == today }?.let { (t, r) -> rows += r; kept[k] = t }
            }
        }
        if (ok == 0 && last != null) throw last
        return TypeRead(rows, notAllowed, failed, kept)
    }
}
