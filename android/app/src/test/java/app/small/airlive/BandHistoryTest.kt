package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class BandHistoryTest {
    private val day = Instant.parse("2026-12-05T18:30:00Z") // local midnight in India
    private val now = Instant.parse("2026-12-06T08:00:00Z")
    private fun at(h: Long) = day.plusSeconds(h * 3600)
    private val band = "com.fitbit.FitbitMobile"
    private val phone = "com.google.android.apps.fitness"

    @Test fun countsOnlyTheBandAndListsOtherSources() {
        val rows = listOf(
            HcRow(Kind.STEPS, band, at(1), at(2), 1200.0),
            HcRow(Kind.STEPS, band, at(3), at(4), 800.0),
            HcRow(Kind.STEPS, phone, at(1), at(2), 5000.0), // the phone's own count: never added
            HcRow(Kind.STEPS, band, at(-5), at(-4), 999.0), // yesterday
            HcRow(Kind.DISTANCE, band, at(1), at(4), 1500.0),
            HcRow(Kind.HEART_RATE, band, at(2), at(2), 58.0),
            HcRow(Kind.HEART_RATE, band, at(3), at(3), 91.0),
        )
        val d = BandHistory.summarize(rows, day, now)
        assertEquals(band, d.source)
        assertEquals(2000L, d.steps)
        assertEquals(1500.0, d.distanceM!!, 1e-9)
        assertEquals(mapOf(phone to 1), d.excluded)
        assertEquals(58, d.hrLow); assertEquals(91, d.hrHigh); assertEquals(2, d.hrCount)
        assertEquals(at(4), d.newest)
    }

    @Test fun latestValuesForSleepAndVitals() {
        val rows = listOf(
            HcRow(Kind.SLEEP, band, at(-30), at(-22), 400.0),
            HcRow(Kind.SLEEP, band, at(-2), at(6), 432.0),
            HcRow(Kind.RESTING_HR, band, at(-20), at(-20), 64.0),
            HcRow(Kind.RESTING_HR, band, at(6), at(6), 61.0),
            HcRow(Kind.HRV, band, at(5), at(5), 42.5),
            HcRow(Kind.SPO2, band, at(5), at(5), 96.0),
        )
        val d = BandHistory.summarize(rows, day, now)
        assertEquals(432, d.sleepMin); assertEquals(at(6), d.sleepEnd)
        assertEquals(61, d.restingHr); assertEquals(42.5, d.hrvMs!!, 1e-9); assertEquals(96.0, d.spo2!!, 1e-9)
        assertNull(d.steps)
    }

    @Test fun otherSensorsStagesOfLatestNightOnly() {
        val rows = listOf(
            HcRow(Kind.SLEEP, band, at(-30), at(-22), 400.0),
            HcRow(Kind.DEEP, band, at(-29), at(-28), 60.0), // the night before: not counted
            HcRow(Kind.SLEEP, band, at(-2), at(6), 432.0),
            HcRow(Kind.DEEP, band, at(-1), at(0), 50.0),
            HcRow(Kind.DEEP, band, at(3), at(4), 25.0),
            HcRow(Kind.REM, band, at(2), at(3), 95.0),
            HcRow(Kind.LIGHT, band, at(0), at(2), 250.0),
            HcRow(Kind.AWAKE, band, at(4), at(5), 12.0),
            HcRow(Kind.SKIN_TEMP, band, at(-30), at(-22), 0.9),
            HcRow(Kind.SKIN_TEMP, band, at(-2), at(6), -0.4),
            HcRow(Kind.VO2MAX, band, at(-200), at(-200), 41.0),
            HcRow(Kind.VO2MAX, band, at(-50), at(-50), 42.5),
            HcRow(Kind.CADENCE, band, at(7), at(7), 96.0),
            HcRow(Kind.CADENCE, band, at(8), at(8), 118.0),
            HcRow(Kind.CADENCE, band, at(-5), at(-5), 160.0), // yesterday
            HcRow(Kind.ELEVATION, band, at(7), at(8), 9.0),
            HcRow(Kind.ELEVATION, band, at(9), at(10), 3.0),
            HcRow(Kind.SKIN_TEMP, phone, at(-2), at(6), 2.0), // not the band
        )
        val d = BandHistory.summarize(rows, day, now)
        assertEquals(75, d.deepMin); assertEquals(95, d.remMin); assertEquals(250, d.lightMin); assertEquals(12, d.awakeMin)
        assertEquals(-0.4, d.skinTempDeltaC!!, 1e-9)
        assertEquals(42.5, d.vo2max!!, 1e-9)
        assertEquals(118, d.cadencePeak)
        assertEquals(12.0, d.elevationM!!, 1e-9)
    }

    @Test fun motionBlocksNightTimelineAndDetail() {
        val now = day.plusSeconds(2 * 3600) // 02:00 local: 12 blocks of 10 min
        fun m(min: Long) = day.plusSeconds(min * 60)
        val rows = listOf(
            HcRow(Kind.STEPS, band, m(5), m(15), 100.0), // half in block 0, half in block 1
            HcRow(Kind.STEPS, band, m(-5), m(5), 40.0), // straddles midnight: only today's half goes in a block
            HcRow(Kind.STEPS, band, m(60), m(61), 30.0),
            HcRow(Kind.STEPS, phone, m(20), m(30), 999.0), // the phone's own count: never shown
            HcRow(Kind.HEART_RATE, band, m(1), m(1), 70.0),
            HcRow(Kind.HEART_RATE, band, m(1).plusSeconds(5), m(1).plusSeconds(5), 71.0),
            HcRow(Kind.HEART_RATE, band, m(1).plusSeconds(10), m(1).plusSeconds(10), 72.0),
            HcRow(Kind.HEART_RATE, band, m(1).plusSeconds(15), m(1).plusSeconds(15), 72.0),
            HcRow(Kind.HEART_RATE, band, m(11).plusSeconds(15), m(11).plusSeconds(15), 80.0), // a 10 min gap: the median stays 5 s
            HcRow(Kind.SLEEP, band, at(-30), at(-22), 400.0),
            HcRow(Kind.LIGHT, band, at(-29), at(-28), 60.0), // the night before: not on the timeline
            HcRow(Kind.SLEEP, band, at(-8), at(-1), 360.0),
            HcRow(Kind.AWAKE, band, at(-2), at(-1), 60.0),
            HcRow(Kind.DEEP, band, at(-7), at(-6), 60.0),
            HcRow(Kind.REM, band, at(-3), at(-2), 60.0),
        )
        val d = BandHistory.summarize(rows, day, now)
        assertEquals(listOf(70, 50, 0, 0, 0, 0, 30, 0, 0, 0, 0, 0), d.stepBins)
        assertEquals(170L, d.steps) // the day total still counts whole records
        assertEquals(600L, d.grainS[Kind.STEPS]) // records of 10, 10 and 1 min: median 10 min
        assertEquals(5L, d.grainS[Kind.HEART_RATE])
        assertNull(d.grainS[Kind.SPO2])
        assertEquals(at(-8), d.sleepStart)
        assertEquals(listOf(Kind.DEEP, Kind.REM, Kind.AWAKE), d.stages.map { it.kind })
    }

    @Test fun moreTypesLatestSummedAndPeak() {
        val rows = listOf(
            HcRow(Kind.WEIGHT, band, at(-200), at(-200), 73.1),
            HcRow(Kind.WEIGHT, band, at(-20), at(-20), 70.0), // newest wins
            HcRow(Kind.BP_SYS, band, at(3), at(3), 118.0),
            HcRow(Kind.BP_DIA, band, at(3), at(3), 76.0),
            HcRow(Kind.WATER, band, at(2), at(2), 0.5),
            HcRow(Kind.WATER, band, at(5), at(5), 0.75), // summed over today
            HcRow(Kind.WATER, band, at(-3), at(-3), 2.0), // yesterday: left out
            HcRow(Kind.SPEED, band, at(6), at(6), 5.2),
            HcRow(Kind.SPEED, band, at(6).plusSeconds(5), at(6).plusSeconds(5), 6.8), // today's top
            HcRow(Kind.WEIGHT, phone, at(4), at(4), 99.0), // not the band's source: never shown
            HcRow(Kind.STEPS, band, at(1), at(2), 1200.0),
        )
        val d = BandHistory.summarize(rows, day, now)
        assertEquals(70.0, d.more.getValue(Kind.WEIGHT), 1e-9)
        assertEquals(118.0, d.more.getValue(Kind.BP_SYS), 1e-9); assertEquals(76.0, d.more.getValue(Kind.BP_DIA), 1e-9)
        assertEquals(1.25, d.more.getValue(Kind.WATER), 1e-9)
        assertEquals(6.8, d.more.getValue(Kind.SPEED), 1e-9)
        assertNull(d.more[Kind.HEIGHT])
    }

    @Test fun thirtyDaysOneValueADay() {
        val zone = java.time.ZoneId.of("Asia/Kolkata")
        val rows = listOf(
            HcRow(Kind.SLEEP, band, at(-26), at(-18), 420.0), // night ending 5 Dec local
            HcRow(Kind.SLEEP, band, at(-2), at(6), 400.0), // night ending 6 Dec
            HcRow(Kind.SLEEP, band, at(13), at(14), 30.0), // a nap on 6 Dec: added to that day
            HcRow(Kind.RESTING_HR, band, at(5), at(5), 60.0),
            HcRow(Kind.RESTING_HR, band, at(9), at(9), 62.0), // two on one day: averaged
            HcRow(Kind.RESTING_HR, band, at(-20), at(-20), 64.0),
            HcRow(Kind.RESTING_HR, phone, at(5), at(5), 90.0), // not the band
        )
        val t = BandHistory.daily(rows, zone, band)
        val d5 = java.time.LocalDate.parse("2026-12-05"); val d6 = java.time.LocalDate.parse("2026-12-06")
        assertEquals(listOf(DayPoint(d5, 420.0), DayPoint(d6, 430.0)), t[Kind.SLEEP])
        assertEquals(listOf(DayPoint(d5, 64.0), DayPoint(d6, 61.0)), t[Kind.RESTING_HR])
        val (last, avg) = BandHistory.latestAndAverage(listOf(DayPoint(d6, 61.0), DayPoint(d5.minusDays(1), 60.0), DayPoint(d5, 64.0)))!!
        assertEquals(d6, last.date); assertEquals(62.0, avg!!, 1e-9)
        assertNull(BandHistory.latestAndAverage(listOf(DayPoint(d6, 61.0)))!!.second)
        assertNull(BandHistory.latestAndAverage(emptyList()))
    }

    @Test fun heartRateBlocksAverageEachTenMinutes() {
        val now = day.plusSeconds(3600) // 01:00 local: 6 blocks
        fun m(min: Long) = day.plusSeconds(min * 60)
        val rows = listOf(
            HcRow(Kind.HEART_RATE, band, m(-1), m(-1), 99.0), // before midnight: left out
            HcRow(Kind.HEART_RATE, band, m(1), m(1), 60.0),
            HcRow(Kind.HEART_RATE, band, m(2), m(2), 63.0),
            HcRow(Kind.HEART_RATE, band, m(25), m(25), 80.0),
            HcRow(Kind.HEART_RATE, phone, m(45), m(45), 120.0), // not the band
        )
        val d = BandHistory.summarize(rows, day, now)
        assertEquals(listOf(62, null, 80, null, null, null), d.hrBins)
    }

    @Test fun noStagesWhenTheNightHasNone() {
        val d = BandHistory.summarize(listOf(HcRow(Kind.SLEEP, band, at(-2), at(6), 432.0)), day, now, unsupported = setOf(Kind.SKIN_TEMP))
        assertNull(d.deepMin); assertNull(d.remMin); assertNull(d.skinTempDeltaC); assertEquals(setOf(Kind.SKIN_TEMP), d.unsupported)
    }

    @Test fun noBandDataMeansNoSource() {
        val d = BandHistory.summarize(listOf(HcRow(Kind.STEPS, phone, at(1), at(2), 300.0)), day, now)
        assertNull(d.source); assertNull(d.steps); assertEquals(mapOf(phone to 1), d.excluded)
    }
}
