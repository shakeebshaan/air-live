package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 4.14b fork D renders: X17 the Trends card and the patterns screen, X18 the week by hour map, X19 the best-day recipe, X20
 * the slump finder, X21 seasons, each with its too-few state; light and dark. Made-up data only (the 3.4 sample history,
 * made-up tags and notes).
 */
internal object PatShots {
    val today: LocalDate = Sample34.today
    private val zone = Sample34.zone

    /** Made-up travel days (the sample's 12 days away) and festival days (four a year at the end of October). */
    private val tags: Map<LocalDate, String> by lazy {
        val away = (0 until 12).associate { today.minusDays(610L + it) to DayTag.TRAVEL.key }
        val fest = (2024..2026).flatMap { y -> (27..30).map { LocalDate.of(y, 10, it) } }.filter { it.isBefore(today) }.associateWith { DayTag.FESTIVAL.key }
        away + fest
    }

    private val notes: Map<LocalDate, List<String>> by lazy {
        (1..365).filter { it % 23 == 0 || it % 37 == 0 }.associate { k -> today.minusDays(k.toLong()) to listOf(if (k % 23 == 0) "Late night" else "Long drive") }
    }

    /** 5.2 B7 (X21): made-up public holidays of a phone's holiday calendar (India's, 2025 and 2026). */
    val holidays: Holidays by lazy {
        val d = listOf("2025-01-26", "2025-03-14", "2025-03-31", "2025-04-18", "2025-08-15", "2025-08-27", "2025-10-02", "2025-10-21",
            "2025-11-05", "2025-12-25", "2026-01-26", "2026-03-04", "2026-03-21", "2026-04-03", "2026-08-15", "2026-09-14", "2026-10-02",
            "2026-11-08", "2026-11-24").map { LocalDate.parse(it) }.filter { it.isBefore(today) }.toSet()
        Holidays(HolState.READ, d, listOf("Holidays in India"))
    }

    private fun input(days: List<DayRec>, hol: Holidays = Holidays()): PatIn {
        val by = days.associateBy { it.date }
        val keep = by.keys
        val hours = (1..Patterns.DAYS).mapNotNull { k ->
            val d = today.minusDays(k.toLong())
            if (d !in keep) null else Sample34.minutes(d)?.let { Patterns.hoursFor(it, by, Sample34.zones, zone) }
        }
        return PatIn(today, days, Sample34.scores.filterKeys { it in keep }, hours, tags.filterKeys { it in keep }, notes, emptyMap(), zone, true, hol)
    }

    /** Everything worked out on the sample's 3 years. */
    val full: PatternsUi by lazy { Patterns.all(input(Sample34.days)) }

    /** The first 50 days only: too few for every view. */
    val thin: PatternsUi by lazy { Patterns.all(input(Sample34.days.filter { !it.date.isBefore(today.minusDays(50)) })) }

    private fun state(u: PatternsUi): UiState = CS.ui.copy(out = CS.ui.out.copy(patterns = u))

    val ui: UiState by lazy { state(full) }
    /** 5.2 B7: the same with the holiday calendar read, and with none on the phone. */
    val holUi: UiState by lazy { state(Patterns.all(input(Sample34.days, holidays))) }
    val noHolUi: UiState by lazy { state(full.copy(holidays = Holidays(HolState.NONE))) }
    val few: UiState by lazy { state(thin) }
    /** Still working it out (the first minute after start). */
    val working: UiState by lazy { state(PatternsUi(ready = true)) }

    fun route(id: String): List<String> = listOf(X414b.ROUTE + id)
}

class ClearPatternsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // X17
    @Test fun trendsCard() = paparazzi.afterAlone(PatShots.ui, "Trends") { PatternsTrendsCard(it) }
    @Test fun trendsCardTooFew() = paparazzi.afterAlone(PatShots.few, "Trends") { PatternsTrendsCard(it) }
    @Test fun trendsCardWorking() = paparazzi.afterAlone(PatShots.working, "Trends") { PatternsTrendsCard(it) }
    @Test fun patternsScreen() = paparazzi.both(PatShots.ui, tab = 4, stack = PatShots.route("pattern"))
    @Test fun patternsScreenTooFew() = paparazzi.both(PatShots.few, tab = 4, stack = PatShots.route("pattern"))

    // X18
    @Test fun weekByHourMap() = paparazzi.both(PatShots.ui, tab = 4, stack = PatShots.route("pattern") + PatShots.route("pattern/hours"))

    // X19
    @Test fun bestDayRecipe() = paparazzi.both(PatShots.ui, tab = 4, stack = PatShots.route("pattern/best"))
    @Test fun bestDayRecipeTooFew() = paparazzi.both(PatShots.few, tab = 4, stack = PatShots.route("pattern/best"))

    // X20
    @Test fun slumpFinder() = paparazzi.both(PatShots.ui, tab = 4, stack = PatShots.route("pattern/slumps"))

    // X21
    @Test fun seasons() = paparazzi.both(PatShots.ui, tab = 4, stack = PatShots.route("pattern/seasons"))
    @Test fun seasonsTooFew() = paparazzi.both(PatShots.few, tab = 4, stack = PatShots.route("pattern/seasons"))
}
