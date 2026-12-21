package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 6.0 row 2 (critic round 3: C-56, C-59, C-61, C-64, C-65, C-66, C-70; P-28..P-31, P-37): the shared helpers, one at a
 * time, on made-up input. 6.0 C-97: these check the helpers only; that every page reads them (the same quantity printing
 * the same string on the tab and the pages it opens) is R60_R4PagesTest, which builds the pages themselves.
 */
class R60_2Test {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 9)
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()

    @After fun midnightAgain() { DayClock.endMin = 0 }

    // ---------------------------------------------------------------- steps: one number (C-56, P-29)

    @Test fun theHeroThePaceAndTheStepsScreenReadOneStepsNumber() {
        val band = BandDay(source = "org.example.band", excluded = emptyMap(), steps = 8_800, readAt = at(d, 19, 25), stepsNewest = at(d, 19, 0))
        val merged = DaySteps(d, 8_800, 700)
        val s = UiState(history = band, hc = HcState.READY, phoneDays = mapOf(d to merged))
        val steps = StepsNow.steps(s, d, zone)!!
        assertEquals(9_500L, steps)
        assertEquals(700L, StepsNow.phoneAdded(steps, band.steps))
        // the forecast starts from the same number: the hero's 9,500 is never next to an 8,800 "so far"
        val fc = Forecast(8_800, 9_900, 10_000, 1, List(20) { 400 }, List(24) { it * 450 }, 14) // round 6 C-129: 100 short = 1 min of walking
        val f = StepsNow.forecast(fc, steps)
        assertEquals(9_500, f.soFar)
        assertEquals(10_600, f.projected)
        // no phone steps: the band's own count, the forecast untouched
        val bandOnly = s.copy(phoneDays = emptyMap())
        assertEquals(8_800L, StepsNow.steps(bandOnly, d, zone))
        assertEquals(fc, StepsNow.forecast(fc, 8_800))
    }

    @Test fun aMergeMadeFromAnOlderBandCountIsNotUsed() {
        val band = BandDay(source = "org.example.band", excluded = emptyMap(), steps = 9_000, readAt = at(d, 19, 25))
        val s = UiState(history = band, hc = HcState.READY, phoneDays = mapOf(d to DaySteps(d, 8_000, 900)))
        assertEquals(9_000L, StepsNow.steps(s, d, zone))
    }

    // ---------------------------------------------------------------- the step target: one goal (P-31)

    @Test fun theStreakCountsDaysAtTheStepGoalNotAFixed8000() {
        // three days of 9,000: a run of 3 at an 8,000 goal, none at 10,000
        val days = (0L..2L).map { DayRec(d.minusDays(it), steps = 9_000) }
        val at10k = Insights.records(days, d, goal = 10_000)!!
        assertEquals(0, at10k.current)
        assertEquals(10_000, at10k.goal)
        val at8k = Insights.records(days, d, goal = 8_000)!!
        assertEquals(3, at8k.current)
        assertEquals(8_000, at8k.goal)
    }

    // ---------------------------------------------------------------- active minutes: one rule (C-59, P-28)

    @Test fun activeMinutesUseOneRuleAndSayItInBpm() {
        val z = Zones.of(40, 60)!!
        // 40 % and 60 % of the reserve from resting 60 to the estimated top
        val mod = ActiveRule.from(z, ActiveRule.MODERATE)
        val vig = ActiveRule.from(z, ActiveRule.VIGOROUS)
        assertEquals(0, ActiveRule.points(mod - 1, z))
        assertEquals(1, ActiveRule.points(mod, z))
        assertEquals(1, ActiveRule.points(vig - 1, z))
        assertEquals(2, ActiveRule.points(vig, z))
        assertEquals("$mod–${vig - 1} bpm", ActiveRule.moderateRange(z))
        assertEquals("$vig bpm and up", ActiveRule.vigorousFrom(z))
        // Insights' 7-day count is the same rule: 30 minutes at the vigorous floor = 60, 30 at the moderate floor = 30
        val day = d.minusDays(1)
        val hr = IntArray(1440).also { a -> for (i in 600 until 630) a[i] = vig; for (i in 700 until 730) a[i] = mod }
        val act = Insights.active(mapOf(day to Minutes(day, hr, IntArray(1440))), d, z)!!
        assertEquals(30, act.moderate)
        assertEquals(30, act.vigorous)
        assertEquals(90, act.total)
    }

    @Test fun activeMinutesCountTheSevenFinishedDaysNotToday() {
        val z = Zones.of(40, 60)!!
        val vig = ActiveRule.from(z, ActiveRule.VIGOROUS)
        val hr = IntArray(1440).also { a -> for (i in 600 until 610) a[i] = vig }
        // today's 10 minutes stand apart (Week7): only yesterday's count
        val act = Insights.active(mapOf(d to Minutes(d, hr, IntArray(1440)), d.minusDays(1) to Minutes(d.minusDays(1), hr, IntArray(1440))), d, z)!!
        assertEquals(20, act.total)
        assertEquals(Week7.days(d, true), (6 downTo 0).map { d.minusDays(1 + it.toLong()) })
    }

    // ---------------------------------------------------------------- resting and HRV: one value, dated (C-66, P-30)

    @Test fun restingIsTheDaysOwnElseTheNewestDated() {
        val older = mapOf(d.minusDays(1) to 61, d.minusDays(3) to 58, d.minusDays(40) to 50)
        assertEquals(Dated(57, d), HeartFacts.rest(d, 57, older))
        assertEquals(Dated(61, d.minusDays(1)), HeartFacts.rest(d, null, older))
        // older than 30 days is never shown as yours
        assertNull(HeartFacts.rest(d, null, mapOf(d.minusDays(40) to 50)))
        assertEquals("58 bpm · yesterday", HeartFacts.restWords(Dated(58, d.minusDays(1)), d))
        assertEquals("58 bpm", HeartFacts.restWords(Dated(58, d), d))
    }

    @Test fun hrvIsTheNewestNightWithItsDate() {
        val known = mapOf(d.minusDays(2) to 41.0, d.minusDays(9) to 50.0)
        assertEquals(Dated(41.0, d.minusDays(2)), HeartFacts.hrv(d, known))
        assertNull(HeartFacts.hrv(d, mapOf(d.minusDays(9) to 50.0)))
    }

    @Test fun recoveryIsTheNewestDropDatedWithItsUsual() {
        val tests = (1..4).map { RecoveryResult(at(d.minusDays(it.toLong() * 3), 10).epochSecond, 160, 20, 30 + it, false) }
        val r = HeartFacts.recovery(HeartFacts.drops(tests, emptyList()), Instant.MAX, zone)!!
        assertEquals(31, r.newest.drop2)
        assertEquals(33, r.usual)
        assertTrue(HeartFacts.recoveryWords(r, d, zone).startsWith("in 2 min in a recovery test · "))
    }

    // ---------------------------------------------------------------- weight: the latest, dated (P-37)

    @Test fun weightSaysItsDate() {
        assertEquals("71.0 kg on " + Fmt.date(d.minusDays(5), d), WeightFacts.words(Dated(71.0, d.minusDays(5)), d))
        assertEquals("71.0 kg yesterday", WeightFacts.words(Dated(71.0, d.minusDays(1)), d))
    }

    // ---------------------------------------------------------------- last night: one rule for Sleep and Today (C-61)

    private fun night(end: Instant, h: Long = 8) = Sleep(end.minusSeconds(h * 3600), end, (h * 60 - 20).toInt())

    @Test fun sleepAndTodayPickTheSameLastNight() {
        val n = night(at(d, 7, 5))
        val band = BandDay(source = "org.example.band", excluded = emptyMap(), sleepMin = n.asleep, sleepStart = n.start, sleepEnd = n.end, readAt = at(d, 9, 0))
        val p = LastNight.pick(band, emptyList(), d, zone)
        assertEquals(d, p.night!!.date)
        assertEquals(n.asleep, p.night!!.sleep.asleep)
        assertNull(p.older)
    }

    @Test fun beforeLastNightSyncsTheOlderNightIsNamedAsItsOwn() {
        val year = listOf(DayRec(d.minusDays(1), night = night(at(d.minusDays(1), 7, 0))))
        val p = LastNight.pick(null, year, d, zone)
        assertNull(p.night)
        assertTrue(p.older!!.older)
        assertEquals("Mon night", LastNight.name(d.minusDays(1)))
        assertEquals("Last night not synced yet · showing Mon night", LastNight.showing(p.older!!))
        // nothing from two nights ago
        assertNull(LastNight.pick(null, listOf(DayRec(d.minusDays(2), night = night(at(d.minusDays(2), 7, 0)))), d, zone).older)
    }

    // ---------------------------------------------------------------- the day end (C-70)

    @Test fun aNightEndingBeforeTheDayEndBelongsToTheDayBefore() {
        DayClock.endMin = 240
        val early = night(at(d, 3, 0), 5)
        val (n, _) = DayMath.nightAndNaps(d, zone, listOf(early))
        assertNull(n)
        assertEquals(early, DayMath.nightAndNaps(d.minusDays(1), zone, listOf(early)).first)
        DayClock.endMin = 0
        assertEquals(early, DayMath.nightAndNaps(d, zone, listOf(early)).first)
    }

    @Test fun phoneStepsAreCutAtTheDayEnd() {
        DayClock.endMin = 240
        val (s, e) = StepsMerge.bounds(d, zone)
        assertEquals(at(d, 4).toEpochMilli(), s)
        assertEquals(at(d.plusDays(1), 4).toEpochMilli(), e)
        DayClock.endMin = 0
        assertEquals(at(d, 0).toEpochMilli() to at(d.plusDays(1), 0).toEpochMilli(), StepsMerge.bounds(d, zone))
    }

    @Test fun heartNowHoursAreNamedFromTheDayStart() {
        assertEquals(0, DayCut.clockHour(0, 0))
        assertEquals(4, DayCut.clockHour(0, 240))
        assertEquals(14, DayCut.clockHour(10, 240))
        assertEquals(3, DayCut.clockHour(23, 240))
        val mins = List(1440) { i -> if (i in 600 until 660) 150 else null }
        val hours = DayCut.livedHours(mins)
        assertEquals(60, hours[10].size)
        assertFalse(hours[9].isNotEmpty())
    }
}
