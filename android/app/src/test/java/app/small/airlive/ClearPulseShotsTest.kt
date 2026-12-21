package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.10 fork A renders: O2 minutes at each heart rate and O3 where your heartbeats went (Heart now), O4 calm minutes and
 * O15 the reset menu (Stress), T2 meeting load (Your heart in your day, and its days screen), T13 last time you looked like
 * this (Readiness, and its screen). Made-up values only: the sample's minutes, made-up activity changes, actions and events.
 */
internal object PulseSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = Sample34.today
    private const val MIN = 60_000L
    private const val DAY = 86_400_000L
    val nowMs: Long = Sample.now.toEpochMilli()
    private val recs: Map<LocalDate, DayRec> = Sample34.days.associateBy { it.date }
    private val sleeps: List<Sleep> = Sample34.days.filter { !it.date.isBefore(today.minusDays(16)) }.flatMap { listOfNotNull(it.night) + it.naps }
    private val work: List<Pair<Long, Long>> = Sample31.workouts.map { it.start.toEpochMilli() to it.end.toEpochMilli() }
    private val restUsual: Double? = Stats.median(Sample34.days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(30)) }.mapNotNull { it.rest })

    private fun stamp(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    /** A made-up day of activity changes: a walk and a drive in the morning, a walk at lunch, a drive home, a bike ride on some days. */
    private fun marks(d: LocalDate): List<DoingMark> {
        val s = stamp(d)
        val k = d.toEpochDay().toInt()
        val at = { h: Int, m: Int -> s + (h * 60 + m) * MIN }
        return buildList {
            add(DoingMark(at(7, 20), Doing.STILL, 'g'))
            add(DoingMark(at(7, 40 + k % 7), Doing.WALK, 'g'))
            add(DoingMark(at(8, 5), Doing.VEHICLE, 'g'))
            add(DoingMark(at(8, 45), Doing.STILL, 'g'))
            add(DoingMark(at(12, 30), Doing.WALK, 'g'))
            add(DoingMark(at(12, 55), Doing.STILL, 'g'))
            if (k % 3 == 1) { add(DoingMark(at(16, 50), Doing.BIKE, 'g')); add(DoingMark(at(17, 20), Doing.STILL, 'g')) }
            add(DoingMark(at(17, 30), Doing.VEHICLE, 'g'))
            add(DoingMark(at(18, 5), Doing.STILL, 'g'))
        }
    }

    /** One day as the part works it out (today: up to [Sample.now], or the first [cut] minutes). */
    fun day(d: LocalDate, cut: Int? = null, rest: Double? = recs[d]?.rest ?: restUsual): PulseDay? {
        val m = Sample34.minutes(d) ?: return null
        val st = stamp(d)
        val upTo = cut ?: if (d == today) ((nowMs - st) / MIN).toInt().coerceIn(0, m.size) + 1 else m.size
        val asleep = DayMath.asleepMask(m, zone, sleeps)
        val wk = Pulse.mask(st, m.size, work)
        val doing = Pulse.doings(st, m.size, marks(d))
        val blocks = Pulse.blocks(m.hr, m.steps, asleep, wk, doing, upTo)
        val calm = rest?.let { Pulse.calm(m, it, if (recs[d]?.rest != null) RestFrom.DAY else RestFrom.USUAL, asleep, upTo) }
        return PulseDay(d, Pulse.counts(m.hr, upTo), m.hr.take(upTo).count { it > 0 }, upTo, st, blocks, calm, false)
    }

    private val fullDays: Map<LocalDate, PulseDay> by lazy {
        (0..Pulse.USUAL_SPAN).mapNotNull { day(today.minusDays(it.toLong())) }.associateBy { it.date }
    }

    val resets = listOf("A 5-minute walk", "Two minutes of breathing", "A glass of water", "Step outside")

    /** Made-up taps over three weeks with their changes (bpm before, 10 minutes after), and one still waiting. */
    val taken: List<ResetTake> = listOf(
        ResetTake(nowMs - 19 * DAY - 5 * 3_600_000L, "A 5-minute walk", 88, 79),
        ResetTake(nowMs - 15 * DAY - 2 * 3_600_000L, "Two minutes of breathing", 84, 80),
        ResetTake(nowMs - 12 * DAY - 4 * 3_600_000L, "A 5-minute walk", 91, 84),
        ResetTake(nowMs - 9 * DAY - 3 * 3_600_000L, "Two minutes of breathing", 86, 83),
        ResetTake(nowMs - 6 * DAY - 6 * 3_600_000L, "A glass of water", 82, 83),
        ResetTake(nowMs - 4 * DAY - 1 * 3_600_000L, "A 5-minute walk", 87, 76),
        ResetTake(nowMs - 2 * DAY - 5 * 3_600_000L, "Two minutes of breathing", 85, 81),
        ResetTake(nowMs - 1 * DAY - 2 * 3_600_000L, "A 5-minute walk", 89, 83),
        ResetTake(nowMs - 4 * MIN, "Two minutes of breathing"),
    )

    /** Made-up busy events over the last 30 weekdays: 0 to about 5 hours a day, some back to back. */
    val events: List<MeetEv> = (1..Pulse.MEET_DAYS).flatMap { b ->
        val d = today.minusDays(b.toLong())
        if (d.dayOfWeek.value >= 6) return@flatMap emptyList()
        val s = stamp(d)
        val plan = listOf(
            listOf(30), listOf(60, 30), listOf(30, 60, 60), listOf(60, 60, 60, 30, 60), emptyList(),
            listOf(45), listOf(60, 90, 30, 60), listOf(30, 30), listOf(90, 60, 60, 60, 30), listOf(60),
        )[b % 10]
        var t = s + (9 * 60 + 30) * MIN
        plan.mapIndexed { i, len ->
            val e = MeetEv(t, t + len * MIN)
            t = e.end + (if (i % 3 == 2) 45 else 0) * MIN
            e
        }
    }

    private val meet: MeetLoad by lazy {
        Pulse.meetLoad(Pulse.meetDays(events, zone), recs, { d -> Insights.readiness(Sample34.days, d, 480)?.score },
            today.minusDays(Pulse.MEET_DAYS.toLong()), today.minusDays(1), emptySet())
    }

    val full: PulseUi by lazy { PulseUi(true, nowMs - MIN, fullDays, resets, taken, Pile(22, false), meet) }
    /** Two days of readings so far: no usual shape, no calm usual. */
    val young: PulseUi by lazy {
        PulseUi(true, nowMs - MIN, fullDays.filterKeys { !it.isBefore(today.minusDays(1)) }, emptyList(), emptyList(), Pile(9, false), meet.copy(days = emptyList()))
    }
    /** Today with 45 minutes so far (a day just started). */
    val early: PulseUi by lazy { full.copy(days = fullDays + (today to day(today, cut = 45)!!)) }
    /** A spike in the last hour with no actions of your own yet; the calendar never read. */
    val firstTime: PulseUi by lazy { full.copy(resets = emptyList(), taken = emptyList(), pile = Pile(6, true), meet = null) }

    fun ui(p: PulseUi = full, st: UiState = CS.ui): UiState = st.copy(out = st.out.copy(pulse = p))
    val readiness: UiState get() = ui(st = CS.hist("readiness", inputsAt = Sample34.today))
}

class ClearPulseShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // O2 + O3 (Heart now)
    @Test fun todayAlone() = paparazzi.afterAlone(PulseSamples.ui(), "Heart now") { PulseTodaySections(it) }
    @Test fun todayNoUsualYet() = paparazzi.afterAlone(PulseSamples.ui(PulseSamples.young), "Heart now", only = false) { PulseTodaySections(it) }
    @Test fun todayFewReadings() = paparazzi.afterAlone(PulseSamples.ui(PulseSamples.early), "Heart now", only = false) { PulseTodaySections(it) }

    // O4 + O15 (Stress)
    @Test fun stress() = paparazzi.both(PulseSamples.ui(), tab = 1, stack = listOf("stress"))
    @Test fun stressAlone() = paparazzi.afterAlone(PulseSamples.ui(), "Stress") { PulseStressSections(it) }
    @Test fun stressFirstTime() = paparazzi.afterAlone(PulseSamples.ui(PulseSamples.firstTime), "Stress", only = false) { PulseStressSections(it) }
    @Test fun stressNoUsualYet() = paparazzi.afterAlone(PulseSamples.ui(PulseSamples.young), "Stress", only = false) { PulseStressSections(it) }

    // T2 (Your heart in your day)
    @Test fun meetingLoad() = paparazzi.afterAlone(PulseSamples.ui(), "Your heart in your day") { MeetingLoadSection(it) }
    @Test fun meetingLoadNotRead() = paparazzi.afterAlone(PulseSamples.ui(PulseSamples.firstTime), "Your heart in your day", only = false) { MeetingLoadSection(it) }
    @Test fun meetingDaysScreen() = paparazzi.both(PulseSamples.ui(), tab = 1, stack = listOf("context", X410.ROUTE + "pulse/meetings"))

    // T13 (Readiness)
    @Test fun lookAlike() = paparazzi.afterAlone(PulseSamples.readiness, "Readiness") { LookAlikeSection(it) }
    @Test fun lookAlikeScreen() = paparazzi.both(PulseSamples.readiness, tab = 1, stack = listOf("readiness", X410.ROUTE + "pulse/lookalike"))
    @Test fun readinessWithLookAlike() = paparazzi.both(PulseSamples.readiness, tab = 1, stack = listOf("readiness"))
}
