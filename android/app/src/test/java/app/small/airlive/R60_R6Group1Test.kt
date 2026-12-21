package app.small.airlive

import androidx.health.connect.client.HealthConnectClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/*
 * Critic round 6, group 1: the blockers (C-126 .. C-129) and the first regressions, each on the case the earlier samples
 * could not show: a phone-carried day older than the 14-day merge, their after-midnight bedtime read at 14:00, a phone
 * without Health Connect, and the phone's steps moving the forecast. Made-up numbers, no real readings.
 */
class R60_R6Group1Test {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val today: LocalDate = LocalDate.of(2026, 12, 18)

    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = LocalDateTime.of(d, java.time.LocalTime.of(h, m)).atZone(zone).toInstant()

    // ---------------------------------------------------------------- C-126

    /** 30 days at 10,500 band steps; [carried] had no band steps (round 7 C-151: only such a day keeps a total): the phone's 10,600. */
    private val carried: LocalDate = today.minusDays(20)
    private val days: List<DayRec> = (30 downTo 1).map { k ->
        val d = today.minusDays(k.toLong())
        if (d == carried) DayRec(d, merged = 10_600) else DayRec(d, steps = 10_500)
    }

    @Test
    fun c126TheClosedDaysMergedTotalIsKeptAndOutlivesTheWindow() {
        val dir = tmp.newFolder("history")
        val a = Archive(dir)
        a.load()
        a.put(DayRec(carried, rest = 58.0))
        val phone = mapOf(
            carried to DaySteps(carried, band = null, phone = 10_600, phoneFrom = at(carried, 0).toEpochMilli()),
            today to DaySteps(today, band = 4_000, phone = 900, phoneFrom = at(today, 12).toEpochMilli()),
            today.minusDays(2) to DaySteps(today.minusDays(2), band = 8_000),
        )
        // round 9 P-124: today's band-then-phone total is kept as it goes too (the band to 12:00, the phone after it)
        assertEquals("the closed day the phone added to, and today's band-then-phone total", 2, a.keepMerged(phone, today))
        assertEquals("kept once: the same total is not written again", 0, a.keepMerged(phone, today))
        val b = Archive(dir)
        b.load()
        val r = b.day(carried)!!
        assertEquals(10_600, r.merged)
        assertNull("the band kept no steps that day", r.steps)
        assertEquals(58.0, r.rest!!, 0.0)
        assertEquals(10_600, r.stepsAll)
        assertEquals("round 9 P-124: today's band-then-phone total", 4_900, b.day(today)!!.merged)
        assertTrue("the phone's part after the band's newest steps", b.day(today)!!.bandThenPhone)
        // a line written before round 6 (21 columns) still reads, with nothing kept (round 8 P-124 added a 23rd column)
        val old = DayRec(carried, steps = 9_000).line().substringBeforeLast(',').substringBeforeLast(',')
        assertEquals(21, old.split(',').size)
        assertNull(DayRec.parse(old)!!.merged)
        assertEquals(DayRec(carried, steps = 9_000, merged = 10_600), DayRec.parse(DayRec(carried, steps = 9_000, merged = 10_600).line()))
        // a round-6 / round-7 line (22 columns: merged, no start) reads with no start, so as the whole day
        val r7 = DayRec(carried, steps = 9_000, merged = 10_600).line().substringBeforeLast(',')
        assertEquals(22, r7.split(',').size)
        assertEquals(DayRec(carried, steps = 9_000, merged = 10_600), DayRec.parse(r7))
        // round 7 C-151: once the band's steps for the day arrive, the day is the band's alone, wherever it is read
        assertEquals(9_200, DayRec(carried, steps = 9_200).over(r).stepsAll)
        assertEquals(11_000, DayRec(carried, steps = 11_000, merged = 10_600).stepsAll)
    }

    @Test
    fun c126StreakRecordsHistoryAndCompareCountTheCarriedDayAfter14Days() {
        // the 14-day merge no longer holds the day (phone map empty): the kept total still carries it over the goal
        val r = Insights.records(days, today, goal = 10_000, phone = emptyMap())!!
        assertEquals("the run is unbroken by the carried day", 30, r.current)
        val goal = GoalDays.steps(UiState(), days, null, zone)
        assertEquals(10_600, goal[carried])
        assertTrue(GoalDays.met(goal[carried], 10_000))
        val def = Metrics.byKey.getValue("steps")
        assertEquals(10_600.0, def.ofDay!!.invoke(days.first { it.date == carried })!!, 0.0)
        assertEquals(10_600, RlWeekVs.merged(days, emptyMap()).first { it.date == carried }.steps)
        // the merge's newer total still wins where it is higher
        val newer = mapOf(carried to DaySteps(carried, band = null, phone = 11_000))
        assertEquals(11_000, RlWeekVs.merged(days, newer).first { it.date == carried }.steps)
        // the edge sample's own old phone day (20 days back) reads its kept total on every goal page
        val st = EdgeSample.state
        assertEquals(EdgeSample.OLD_MERGED, GoalDays.steps(st, st.ins!!.year, null, zone)[EdgeSample.oldPhone])
        assertEquals(EdgeSample.OLD_MERGED.toDouble(), EdgeSample.withHistory("steps").hist.data!!.at(EdgeSample.oldPhone)!!, 0.0)
    }

    // ---------------------------------------------------------------- C-127

    /** Their after-midnight night (05:00-13:30, joined), read at 14:00: the day before at 74 bpm, the morning asleep at ~50. */
    private fun dipCore(): Insights.Core {
        val before = today.minusDays(1)
        val hrBefore = IntArray(1440) { m -> if (m in 7 * 60 until 24 * 60) 74 else 0 }
        val hrToday = IntArray(1440) { m ->
            when {
                m < 5 * 60 -> 76
                m < 13 * 60 + 30 -> if (m in 9 * 60 until 9 * 60 + 30) 46 else 52
                m < 14 * 60 -> 82
                else -> 0
            }
        }
        val mins = mapOf(
            before to Minutes(before, hrBefore, IntArray(1440)),
            today to Minutes(today, hrToday, IntArray(1440)),
        )
        val night = Sleep(at(today, 5), at(today, 13, 30), 480, 90, 250, 110, 30)
        val ds = (10 downTo 1).map { DayRec(today.minusDays(it.toLong()), steps = 9_000, rest = 58.0, hrAvg = 70) } + DayRec(today, night = night, rest = 56.0)
        return Insights.core(InsIn(ds, mins, at(today, 14), zone, Zones(35, 58)), ds)
    }

    @Test
    fun c127TheHeartDipIsMeasuredAgainstTheWakingDayBeforeTheNightsLivedDate() {
        val c = dipCore().nightCurve
        assertNotNull(c)
        assertEquals("08:00-22:00 of Thu 17 Dec, never the morning the user slept through", 74, c!!.dayAvg)
        assertEquals(today.minusDays(1), c.avgOn)
        assertFalse(c.avgWhole)
        assertEquals(today.minusDays(1), Insights.dipDay(Sleep(at(today, 5), at(today, 13, 30), 480), zone))
        // a 23:10 bedtime: the day it started on, as before
        assertEquals(today.minusDays(1), Insights.dipDay(Sleep(at(today.minusDays(1), 23, 10), at(today, 7), 440), zone))
        // with the 04:00 day end the lived date is the same day
        EdgeSample.atDayEnd { assertEquals(74, dipCore().nightCurve!!.dayAvg) }
        assertTrue(dipAgainst(c).contains("Thu 17 Dec"))
    }

    @Test
    fun c127AnEarlyBedtimeKeepsItsOwnMinutesOutOfTheWakingAverage() {
        val d = today.minusDays(1)
        val hr = IntArray(1440) { m -> if (m in 8 * 60 until 21 * 60) 80 else if (m >= 21 * 60) 50 else 0 }
        val n = Sleep(at(d, 21), at(today, 5), 470)
        assertEquals(80, Insights.dipAvg(n, mapOf(d to Minutes(d, hr, IntArray(1440))), zone))
    }

    // ---------------------------------------------------------------- C-128

    @Test
    fun c128TheHealthSheetIsOfferedOnlyWhereHealthConnectRuns() {
        assertTrue(HcGate.app(PermSnapshot(34, hc = HcApp.AVAILABLE)))
        assertFalse("below 14 without the app: Install, never the sheet", HcGate.app(PermSnapshot(33, hc = HcApp.MISSING)))
        assertFalse(HcGate.app(PermSnapshot(30, hc = HcApp.UPDATE)))
        assertFalse("Android 8: Health Connect cannot run", HcGate.app(PermSnapshot(27, hc = HcApp.AVAILABLE)))
        assertTrue(HcGate.canAsk(HealthConnectClient.SDK_AVAILABLE))
        assertFalse(HcGate.canAsk(HealthConnectClient.SDK_UNAVAILABLE))
        assertFalse(HcGate.canAsk(HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED))
    }

    // ---------------------------------------------------------------- C-129

    @Test
    fun c129TheWalkMinutesComeFromTheForecastThePageShows() {
        // band 5,000 synced, band forecast 8,600 (14 min short of 10,000), phone +1,000 since the sync
        val band = Forecast(5_000, 8_600, 10_000, 14, emptyList(), emptyList(), 28)
        val f = StepsNow.forecast(band, 6_000)
        assertEquals(9_600, f.projected)
        assertEquals("400 steps short = 4 min at 100 a minute", 4, f.walkMin)
        assertEquals(0, StepsNow.forecast(band, 6_500).walkMin)
        assertEquals("the eased goal of the day", 0, StepsNow.forecast(band, 6_000, 8_000).walkMin)
        assertEquals(14, StepsNow.forecast(band, 5_000).walkMin)
        assertEquals(4, StepsNow.walkMin(10_000, 9_601))
        // the (i) sheet sums the same forecast
        val st = EdgeSample.state
        val shown = StepsNow.forecastOf(st, EdgeSample.today, sampleClock.zone)!!
        val sum = Sums.card("Steps", st, Sample.now, sampleClock.zone)!!
        assertEquals(Fmt.count(shown.projected), sum.result)
        assertTrue(sum.lines.first().contains("this phone"))
    }

    // ---------------------------------------------------------------- regressions (group 2), red on cbb01cdb

    @Test
    fun c132ATailAfterNoonOfANightStartedAfterMidnightIsThatNight() {
        val a = Sleep(at(today, 5), at(today, 11, 40), 380)
        val b = Sleep(at(today, 12, 10), at(today, 13, 30), 75)
        val j = DayMath.join(listOf(a, b), zone)
        assertEquals("05:00-11:40 + 12:10-13:30 is one night", 1, j.size)
        assertEquals(at(today, 13, 30), j[0].end)
        // a night that started before midnight keeps the clock rule: an afternoon nap after a late wake stays a nap
        val late = Sleep(at(today.minusDays(1), 23, 30), at(today, 11, 40), 600)
        assertEquals(2, DayMath.join(listOf(late, b), zone).size)
    }

    @Test
    fun p93TheBedtimeCardLineAddsUp() {
        val wake = at(today, 8, 30).toEpochMilli()
        val o = Opportunity(wake, true, 480, Fall(26, false, 7), wake - (480 + 60 + 26) * 60_000L, 30, extra = 60, owed = 17 * 60 + 37)
        val line = Eve.cardLine(o, wake - 9 * 3_600_000L, zone)
        assertTrue(line, line.contains("${Fmt.dur(480)} of sleep + ${Fmt.dur(60)} of your ${Fmt.dur(17 * 60 + 37)} sleep debt + ${Fmt.dur(26)} awake in bed"))
        assertEquals(Duration.ofMinutes(480 + 60 + 26).toMillis(), o.wakeAt - o.lightsOut)
    }
}
