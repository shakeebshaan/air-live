package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 5.2 B5 (row 8): O5 spikes labelled from T14's climbs up stairs, R8 flights from those climbs on days the band writes no
 * floors, T9 nights from the weather service's sea-level pressure (never mixed with the sensor's in one change). Made-up
 * readings, UTC and India's +05:30. No real data.
 */
class PressureB5Test {
    private val z: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 20)
    private val min = 60_000L
    private val hour = 3_600_000L

    private fun ms(d: LocalDate, h: Int, m: Int = 0, zone: ZoneId = z): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val start = ms(day, 0)

    /** Sensor readings every 15 minutes from 01:00 to 05:00 of [d] at [v]. */
    private fun sensorNight(d: LocalDate, v: Double): List<Hpa> = (0 until 16).map { Hpa(ms(d, 1) + it * 15 * min, v) }

    /** Weather hours on the hour from 00:00 to 06:00 of [d] at [v]. */
    private fun wxNight(d: LocalDate, v: Double): List<Hpa> = (0..6).map { Hpa(ms(d, 0) + it * hour, v) }

    // ------------------------------------------------------------ O5

    @Test fun aSpikeOnTheStairsIsLabelledFromTheClimb() {
        val sp = Spike(ms(day, 10, 0), 70, 100, 'M')
        val climb = listOf(ms(day, 9, 59, 30) to ms(day, 10, 0, 40))
        assertEquals("Stairs · phone pressure", Spikes.label(sp, SpikeCtx(start, climbs = climb)))
        assertEquals("Stairs", Spikes.group("Stairs · phone pressure"))
        // up to 2 minutes after the top
        assertEquals("Stairs · phone pressure", Spikes.label(sp, SpikeCtx(start, climbs = listOf(ms(day, 9, 57) to ms(day, 9, 58)))))
        // from a minute before the start
        assertEquals("Stairs · phone pressure", Spikes.label(sp, SpikeCtx(start, climbs = listOf(ms(day, 10, 1) to ms(day, 10, 2)))))
        assertNull(Spikes.label(sp, SpikeCtx(start, climbs = listOf(ms(day, 10, 2) to ms(day, 10, 3)))))
        assertNull(Spikes.label(sp, SpikeCtx(start, climbs = listOf(ms(day, 9, 50) to ms(day, 9, 57, 59)))))
    }

    private fun ms(d: LocalDate, h: Int, m: Int, s: Int): Long = ms(d, h, m) + s * 1000L

    @Test fun aWorkoutStillComesFirstAndTheClimbBeatsBandSteps() {
        val sp = Spike(ms(day, 10, 0), 70, 100, 'M')
        val climbs = listOf(ms(day, 9, 59) to ms(day, 10, 0))
        val run = listOf(ActSeg(ms(day, 9, 30), ms(day, 10, 30), "Run", ActSrc.SESSION))
        assertEquals("Workout · Run", Spikes.label(sp, SpikeCtx(start, acts = run, climbs = climbs)))
        val steps = IntArray(1440).also { it[599] = 90 }
        assertEquals("Stairs · phone pressure", Spikes.label(sp, SpikeCtx(start, steps = steps, climbs = climbs)))
        assertEquals("Walking · band steps", Spikes.label(sp, SpikeCtx(start, steps = steps)))
    }

    @Test fun theHowSaysTheClimbLabels() {
        assertTrue(Spikes.HOW.contains("pressure sensor"))
        assertTrue(Spikes.HOW.contains("Lift or stairs"))
    }

    // ------------------------------------------------------------ R8

    private fun active(v: Double = 0.5): DoubleArray = DoubleArray(1440) { v }

    @Test fun aClimbOnADayWithNoBandFloorsIsAFlight() {
        val act = active().also { it[600] = 3.0; it[601] = 4.0 }
        // 10:00:20 to 10:01:10, 6 m up = 2 flights: minutes 600 and 601
        val st = PriceMath.stretches(start, act, null, null, null, emptyList(), listOf(Triple(ms(day, 10, 0, 20), ms(day, 10, 1, 10), 6.0)))
        assertEquals(1, st.size)
        val f = st.single()
        assertEquals(PriceKind.FLIGHT, f.kind)
        assertEquals(ms(day, 10, 0), f.start)
        assertEquals(7.0, f.kcal, 1e-9)
        assertEquals(2.0, f.amount, 1e-9)
        assertEquals(3.5, f.price, 1e-9)
    }

    @Test fun theBandsFloorsWinSoNoFlightCountsTwice() {
        val floors = DoubleArray(1440) { Double.NaN }.also { it[600] = 2.0 }
        val st = PriceMath.stretches(start, active(), null, floors, null, emptyList(), listOf(Triple(ms(day, 14, 0), ms(day, 14, 1), 6.0)))
        assertEquals(1, st.count { it.kind == PriceKind.FLIGHT })
        assertEquals(ms(day, 10, 0), st.single { it.kind == PriceKind.FLIGHT }.start)
    }

    @Test fun climbsAMinuteApartJoinAndALaterOneStandsAlone() {
        val runs = PriceMath.climbRuns(start, 1440, listOf(
            Triple(ms(day, 10, 0), ms(day, 10, 0, 50), 3.0),
            Triple(ms(day, 10, 2, 10), ms(day, 10, 2, 50), 4.5),
            Triple(ms(day, 10, 6), ms(day, 10, 6, 40), 3.0),
        ))
        assertEquals(2, runs.size)
        assertEquals(600..602, runs[0].first)
        assertEquals(2.5, runs[0].second, 1e-9)
        assertEquals(606..606, runs[1].first)
        assertEquals(1.0, runs[1].second, 1e-9)
    }

    @Test fun aClimbWithAnUncoveredMinuteOrOutsideTheDayIsLeftOut() {
        val act = active().also { it[600] = Double.NaN }
        assertTrue(PriceMath.stretches(start, act, null, null, null, emptyList(), listOf(Triple(ms(day, 10, 0), ms(day, 10, 0, 30), 3.0))).isEmpty())
        assertTrue(PriceMath.climbRuns(start, 1440, listOf(Triple(start - hour, start - hour + 30_000L, 3.0))).isEmpty())
        assertTrue(PriceMath.climbRuns(start, 1440, listOf(Triple(ms(day, 10, 0), ms(day, 10, 0, 30), 0.0))).isEmpty())
        // a climb ending on a minute's edge stays in its minute
        assertEquals(600..600, PriceMath.climbRuns(start, 1440, listOf(Triple(ms(day, 10, 0), ms(day, 10, 1), 3.0))).single().first)
    }

    @Test fun tenClimbsGiveAFlightPrice() {
        val act = active(1.0)
        val all = (0 until 10).flatMap { k ->
            PriceMath.stretches(start, act, null, null, null, emptyList(), listOf(Triple(ms(day, 8 + k, 0), ms(day, 8 + k, 0, 40), 3.0)))
        }
        val p = PriceMath.prices(all, ms(day, 23)).single { it.kind == PriceKind.FLIGHT }
        assertEquals(10, p.n)
        assertEquals(1.0, p.kcal!!, 1e-9)
    }

    // ------------------------------------------------------------ T9

    @Test fun theWeatherFillsNightsTheSensorMissedButNeverMixesInAChange() {
        val d0 = day
        val d1 = day.plusDays(1)
        val d2 = day.plusDays(2)
        val d3 = day.plusDays(3)
        // the sensor (at height, ~950) has d0 and d1; the weather (sea level, ~1013) has d1, d2 and d3
        val rs = sensorNight(d0, 950.0) + sensorNight(d1, 944.0)
        val wx = wxNight(d1, 1012.0) + wxNight(d2, 1006.0) + wxNight(d3, 1007.5)
        val (ns, ch) = PressureMath.both(rs, wx, z)
        assertEquals(listOf(d0, d1, d2, d3), ns.map { it.date })
        assertEquals(listOf(false, false, true, true), ns.map { it.wx })
        assertEquals(944.0, ns[1].hpa, 1e-9)
        assertEquals(4, ns[2].n)
        // d0: the sensor's change; d1 and d2 from the weather (d1's sensor night has no sensor night after it)
        assertEquals(listOf(d0, d1, d2), ch.map { it.date })
        assertEquals(-6.0, ch[0].change, 1e-9)
        assertFalse(ch[0].wx)
        assertEquals(-6.0, ch[1].change, 1e-9)
        assertTrue(ch[1].wx)
        assertTrue(ch[1].drop)
        assertEquals(1.5, ch[2].change, 1e-9)
        assertTrue(ch[2].wx)
        // no change ever goes from a sensor night to a weather night (950 -> 1006 would be a 56 hPa rise)
        assertTrue(ch.all { kotlin.math.abs(it.change) < 10 })
    }

    @Test fun theSensorsChangeComesFirstWhenBothHaveTheDay() {
        val rs = sensorNight(day, 950.0) + sensorNight(day.plusDays(1), 949.0)
        val wx = wxNight(day, 1012.0) + wxNight(day.plusDays(1), 1003.0)
        val (_, ch) = PressureMath.both(rs, wx, z)
        assertEquals(-1.0, ch.single().change, 1e-9)
        assertFalse(ch.single().wx)
    }

    @Test fun hourlyWeatherMakesANightInAHalfHourZone() {
        val india = ZoneId.of("Asia/Kolkata")
        // hours on the UTC hour are at :30 in India: 01:30, 02:30, 03:30 and 04:30 fall in 01:00-05:00
        val t0 = day.atTime(0, 0).atZone(z).toInstant().toEpochMilli() - 6 * hour
        val wx = (0..10).map { Hpa(t0 + it * hour, 1010.0) }
        assertEquals(4, PressureMath.night(wx, day, india)!!.n)
    }

    @Test fun theWeatherIsAskedOnlyForSmallHoursThatAreOverAndMissing() {
        val now = ms(day, 9)
        // nothing kept: the last two (20th and 19th) are missing
        assertTrue(PressureMath.wxWanted(emptyList(), emptyList(), now, z))
        val both = PressureMath.nights(sensorNight(day, 950.0) + sensorNight(day.minusDays(1), 951.0), z)
        assertFalse(PressureMath.wxWanted(both, emptyList(), now, z))
        // the sensor has the 20th, the weather the 19th
        assertFalse(PressureMath.wxWanted(PressureMath.nights(sensorNight(day, 950.0), z), wxNight(day.minusDays(1), 1012.0), now, z))
        // before 05:00 today's small hours are not over: the 19th and 18th count
        val early = ms(day, 3)
        val older = PressureMath.nights(sensorNight(day.minusDays(1), 950.0) + sensorNight(day.minusDays(2), 951.0), z)
        assertFalse(PressureMath.wxWanted(older, emptyList(), early, z))
        assertTrue(PressureMath.wxWanted(older, emptyList(), now, z))
    }

    @Test fun aNewerAnswerReplacesAnHourAndNothingAfterNowIsKept() {
        val now = ms(day, 9, 20)
        val kept = listOf(Hpa(ms(day, 7), 1010.0), Hpa(ms(day, 8), 1011.0), Hpa(now - 100 * 86_400_000L, 1009.0))
        val got = listOf(Hpa(ms(day, 8), 1011.4), Hpa(ms(day, 9), 1012.0), Hpa(ms(day, 10), 1013.0))
        val all = PressureMath.mergeWx(kept, got, now)
        assertEquals(listOf(ms(day, 7), ms(day, 8), ms(day, 9)), all.map { it.t })
        assertEquals(1011.4, all[1].hpa, 1e-9)
    }

    @Test fun theWeatherReplyIsReadWithItsGaps() {
        val json = """{"latitude":12.5,"longitude":77.5,"utc_offset_seconds":0,"hourly_units":{"time":"unixtime","pressure_msl":"hPa"},""" +
            """"hourly":{"time":[1773964800,1773968400,1773972000,1773975600],"pressure_msl":[1012.3,null,1011.8,99.0]}}"""
        val h = Weather.pressure(json)
        assertEquals(listOf(1773964800_000L, 1773972000_000L), h.map { it.t })
        assertEquals(1012.3, h[0].hpa, 1e-9)
        assertTrue(Weather.pressure("{}").isEmpty())
        assertTrue(Weather.pressure("""{"hourly":{"time":[1],"temperature_2m":[20.0]}}""").isEmpty())
    }

    @Test fun theAskSendsOnlyTheRoundedPlace() {
        val u = Weather.pressureUrl(12.34567, 77.65432)
        assertTrue(u.startsWith("https://api.open-meteo.com/v1/forecast?latitude=12.35&longitude=77.65&"))
        assertTrue(u.contains("hourly=pressure_msl"))
        assertTrue(u.contains("past_hours=${PressureMath.WX_PAST_H}"))
        assertFalse(u.contains("12.3456"))
    }

    @Test fun theLatestWeatherHourCountsForNinetyMinutes() {
        val wx = listOf(Hpa(ms(day, 8), 1010.0))
        assertEquals(1010.0, PressureMath.latest(wx, ms(day, 9, 29), PressureMath.WX_NOW_MS)!!.hpa, 1e-9)
        assertNull(PressureMath.latest(wx, ms(day, 9, 31), PressureMath.WX_NOW_MS))
        assertNull(PressureMath.latest(wx, ms(day, 8, 31)))
    }

    @Test fun theWordsAndThePrivacyLineNameTheWeatherService() {
        assertEquals("3 of 20 night-to-night changes come from the weather service: its pressure is corrected to the sea, so it is compared only with its own nights.",
            GaugesWords.wxLine(3, 20))
        assertTrue(GaugesWords.wxLine(1, 1).startsWith("1 of 1 night-to-night change comes"))
        assertTrue(GaugesText.PRIVACY.contains("Open-Meteo"))
        assertTrue(GaugesText.PRIVACY.contains("rounded to about 1 km"))
        assertTrue(GaugesText.PRIVACY.contains("72 hours"))
    }
}
