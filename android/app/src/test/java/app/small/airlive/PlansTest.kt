package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* 4.5 fork P: O5, S4, S6, T3, U3, U4, U10 on made-up heart rates, days, forecasts, calendars and promises (UTC, so the times read as written). */
class PlansTest {
    private val z: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 11, 20)
    private val min = 60_000L
    private val hour = 3_600_000L
    private val nb = " "
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = LocalDateTime.of(d, LocalTime.of(h, m)).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val start = at(day, 0)

    // ---------------------------------------------------------------- O5 spikes

    private fun secs(n: Int, base: Int = 70, vararg runs: Triple<Int, Int, Int>): IntArray {
        val a = IntArray(n) { base }
        for ((from, to, v) in runs) for (i in from until to) a[i] = v
        return a
    }

    @Test fun aRiseThatHoldsIsOneLiveSpike() {
        val s = Spikes.fromSeconds(start, secs(200, 70, Triple(100, 200, 100)))
        assertEquals(1, s.size)
        assertEquals(start + 100_000L, s[0].t)
        assertEquals(70, s[0].from)
        assertEquals(100, s[0].to)
        assertEquals('L', s[0].src)
        assertEquals(30, s[0].rise)
    }

    @Test fun aOneReadingBlipIsNoSpike() {
        assertTrue(Spikes.fromSeconds(start, secs(200, 70, Triple(100, 101, 100))).isEmpty())
    }

    @Test fun aRiseUnder25IsNoSpike() {
        assertTrue(Spikes.fromSeconds(start, secs(200, 70, Triple(100, 200, 94))).isEmpty())
    }

    @Test fun theTopIsThePeakOfTheNextMinute() {
        val s = Spikes.fromSeconds(start, secs(200, 70, Triple(100, 200, 96), Triple(130, 135, 112)))
        assertEquals(112, s.single().to)
    }

    @Test fun oneSpikePerFiveMinutes() {
        val a = secs(600, 70, Triple(100, 120, 100), Triple(180, 200, 100), Triple(500, 520, 100))
        val s = Spikes.fromSeconds(start, a)
        assertEquals(listOf(start + 100_000L, start + 500_000L), s.map { it.t })
    }

    @Test fun missingSecondsAreSkipped() {
        val a = secs(200, 70, Triple(100, 200, 100), Triple(40, 100, 0))
        // seconds 40-99 empty: no reading in the minute before second 100, so no low to rise from
        val s = Spikes.fromSeconds(start, a)
        assertTrue(s.isEmpty())
        val b = secs(200, 70, Triple(100, 200, 100), Triple(60, 90, 0))
        assertEquals(1, Spikes.fromSeconds(start, b).size)
    }

    @Test fun upToStopsTheScan() {
        assertTrue(Spikes.fromSeconds(start, secs(200, 70, Triple(100, 200, 100)), upTo = 90).isEmpty())
    }

    @Test fun minuteSpikesBetweenTwoSyncedMinutes() {
        val s = Spikes.fromMinutes(start, intArrayOf(70, 72, 100, 101, 75, 76, 77, 110))
        assertEquals(listOf(start + 2 * min, start + 7 * min), s.map { it.t })
        assertEquals(72, s[0].from)
        assertEquals(100, s[0].to)
        assertEquals('M', s[0].src)
    }

    @Test fun aMissingMinuteIsNoSpike() {
        assertTrue(Spikes.fromMinutes(start, intArrayOf(0, 100, 0, 120)).isEmpty())
    }

    @Test fun mergeKeepsTapsAndPrefersTheLiveSpike() {
        val t0 = at(day, 14, 5)
        val kept = listOf(
            Spike(t0, 70, 100, 'M', mine = "Caffeine"),
            Spike(at(day.minusDays(1), 9), 65, 95, 'L', mine = "Startle"),
            Spike(at(day.minusDays(31), 9), 65, 95, 'L', mine = "Stress"),
            Spike(at(day, 9), 66, 99, 'L', phone = "Call"),
            Spike(at(day, 11), 66, 99, 'L'),
        )
        val found = listOf(Spike(t0 + min, 71, 104, 'L'), Spike(t0 + 3 * min, 70, 101, 'M'), Spike(at(day, 16), 68, 98, 'M'))
        val m = Spikes.merge(kept, found, day, z)
        assertEquals(listOf(at(day.minusDays(1), 9), at(day, 9), t0 + min, at(day, 16)), m.map { it.t })
        val live = m.first { it.t == t0 + min }
        assertEquals('L', live.src)
        assertEquals("Caffeine", live.mine)
        assertTrue(m.first { it.t == at(day, 16) }.open)
    }

    private fun spikeAt(h: Int, m: Int) = Spike(at(day, h, m), 70, 100, 'M')

    @Test fun theWorkoutLabelComesFirst() {
        val sp = spikeAt(10, 0)
        val steps = IntArray(1440).also { it[599] = 80 }
        val c = SpikeCtx(start, steps = steps, acts = listOf(ActSeg(at(day, 9, 30), at(day, 10, 30), "Run", ActSrc.SESSION)), calls = listOf(at(day, 9, 59) to at(day, 10, 10)))
        assertEquals("Workout · Run", Spikes.label(sp, c))
    }

    @Test fun bandStepsBeatACall() {
        val sp = spikeAt(10, 0)
        val steps = IntArray(1440).also { it[598] = 45 }
        val c = SpikeCtx(start, steps = steps, calls = listOf(at(day, 9, 59) to at(day, 10, 10)))
        assertEquals("Walking · band steps", Spikes.label(sp, c))
        assertEquals("Call", Spikes.label(sp, SpikeCtx(start, steps = IntArray(1440).also { it[598] = 39 }, calls = listOf(at(day, 9, 59) to at(day, 10, 10)))))
    }

    @Test fun eachSourceLabels() {
        val sp = spikeAt(10, 0)
        assertEquals("Recording", Spikes.label(sp, SpikeCtx(start, acts = listOf(ActSeg(at(day, 9), at(day, 11), "Recording", ActSrc.RECORDED)))))
        assertEquals("Circuit", Spikes.label(sp, SpikeCtx(start, circuits = listOf(at(day, 9, 40) to at(day, 9, 59)))))
        assertEquals("Heart test", Spikes.label(sp, SpikeCtx(start, tests = listOf(at(day, 9, 58) to at(day, 10, 1)))))
        assertEquals("Cycling · phone", Spikes.label(sp, SpikeCtx(start, acts = listOf(ActSeg(at(day, 9, 50), at(day, 10, 20), "Cycle", ActSrc.PHONE)))))
        assertEquals("In a vehicle · phone", Spikes.label(sp, SpikeCtx(start, acts = listOf(ActSeg(at(day, 9, 50), at(day, 10, 20), "Vehicle", ActSrc.PHONE)))))
        assertEquals("Stairs · band floors", Spikes.label(sp, SpikeCtx(start, floors = IntArray(1440).also { it[599] = 1 })))
        assertEquals("Calendar event", Spikes.label(sp, SpikeCtx(start, events = listOf(at(day, 10) to at(day, 11)))))
        assertEquals("Arrived somewhere", Spikes.label(sp, SpikeCtx(start, arrivals = listOf(at(day, 9, 57)))))
        assertEquals("App · Made-up Game", Spikes.label(sp, SpikeCtx(start, apps = listOf(Triple(at(day, 9, 50), at(day, 10, 5), "Made-up Game")))))
        assertNull(Spikes.label(sp, SpikeCtx(start, events = listOf(at(day, 10, 1) to at(day, 11)), arrivals = listOf(at(day, 9, 50)))))
    }

    @Test fun inboxPerDayAndCauses() {
        val all = listOf(
            Spike(at(day.minusDays(1), 20), 70, 99, 'M'),
            Spike(at(day, 9), 70, 99, 'M'),
            Spike(at(day, 11), 70, 99, 'L', mine = "Caffeine"),
            Spike(at(day, 15), 70, 99, 'L', phone = "Walking · band steps"),
            Spike(at(day.minusDays(3), 15), 70, 99, 'L', phone = "Walking · phone", mine = "Exercise"),
        )
        assertEquals(listOf(at(day, 9)), Spikes.inbox(all, day, z).map { it.t })
        val per = Spikes.perDay(all, day, z)
        assertEquals(14, per.size)
        assertEquals(day to 3, per.last())
        assertEquals(day.minusDays(1) to 1, per[12])
        assertEquals(day.minusDays(13), per.first().first)
        assertEquals(listOf("Caffeine" to 1, "Walking" to 1, "Exercise" to 1).toSet(), Spikes.causes(all).toSet())
    }

    @Test fun spikeLinesRoundTrip() {
        val s = Spike(at(day, 9), 70, 99, 'L', "Workout · Run, easy", "Talk or argument")
        val back = Spike.parse(s.line())!!
        assertEquals(s.copy(phone = "Workout · Run; easy"), back)
        assertEquals(Spike(1L, 2, 3, 'M'), Spike.parse(Spike(1L, 2, 3, 'M').line()))
        assertNull(Spike.parse("not,a,spike"))
        assertNull(Spike.parse("x,1,2,L,,"))
    }

    // ---------------------------------------------------------------- S4 days since

    private fun sd(back: Int, hard: Int? = 0, z2: Int? = 30, worn: Int = 900, works: List<SinceWork> = emptyList(), circuits: Int = 0, asleep: Int? = 400) =
        SinceDay(day.minusDays(back.toLong()), hard, z2, worn, works, circuits, asleep)

    @Test fun eachCounterFindsItsLastDay() {
        val days = (0..19).map { b ->
            when (b) {
                1 -> sd(b, z2 = 5)                                                    // a rest day yesterday
                3 -> sd(b, hard = 12)                                                 // a hard effort
                5 -> sd(b, asleep = 460)                                              // a long night
                9 -> sd(b, circuits = 1)                                              // a strength day
                10 -> sd(b, works = listOf(SinceWork("Walk", 65, null, phone = true))) // a long walk, counted by the phone
                else -> sd(b)
            }
        }
        val r = DaysSince.compute(days, day, emptyMap()).associateBy { it.kind }
        assertEquals(3, r[SinceKind.HARD]!!.days)
        assertEquals(day.minusDays(3), r[SinceKind.HARD]!!.last)
        assertFalse(r[SinceKind.HARD]!!.over)
        assertEquals(10, r[SinceKind.WALK]!!.days)
        assertTrue(r[SinceKind.WALK]!!.over)
        assertEquals(1, r[SinceKind.REST]!!.days)
        assertEquals(9, r[SinceKind.STRENGTH]!!.days)
        assertTrue(r[SinceKind.STRENGTH]!!.over)
        assertEquals(5, r[SinceKind.NIGHT]!!.days)
        assertTrue(r[SinceKind.NIGHT]!!.over)
        assertEquals(20, r[SinceKind.NIGHT]!!.looked)
    }

    @Test fun limitsChangeWatch() {
        val days = (0..19).map { if (it == 9) sd(it, circuits = 1) else sd(it) }
        val r = DaysSince.compute(days, day, mapOf(SinceKind.STRENGTH to 10)).first { it.kind == SinceKind.STRENGTH }
        assertEquals(10, r.limit)
        assertFalse(r.over)
    }

    @Test fun thinDataIsNotPastALimit() {
        val r = DaysSince.compute(listOf(sd(0), sd(1)), day, emptyMap())
        val hard = r.first { it.kind == SinceKind.HARD }
        assertNull(hard.last)
        assertNull(hard.days)
        assertEquals(2, hard.looked)
        assertFalse(hard.over)
        val long = DaysSince.compute((0..9).map { sd(it) }, day, emptyMap()).first { it.kind == SinceKind.HARD }
        assertTrue(long.over)
    }

    @Test fun restDayRules() {
        assertTrue(DaysSince.isRest(sd(1, z2 = 9), day))
        assertFalse(DaysSince.isRest(sd(0, z2 = 0), day))                 // today is not over yet
        assertFalse(DaysSince.isRest(sd(1, z2 = 0, worn = 400), day))     // band off too long
        assertFalse(DaysSince.isRest(sd(1, z2 = null), day))              // zones not known
        assertFalse(DaysSince.isRest(sd(1, z2 = 0, circuits = 1), day))
        assertFalse(DaysSince.isRest(sd(1, z2 = 0, works = listOf(SinceWork("Yoga", 30, 1))), day))
        assertTrue(DaysSince.isRest(sd(1, z2 = 0, works = listOf(SinceWork("Walk", 20, null, phone = true))), day))
    }

    @Test fun hardWalkAndStrengthRules() {
        assertTrue(DaysSince.isHard(sd(1, hard = 0, works = listOf(SinceWork("Run", 30, 3)))))
        assertFalse(DaysSince.isHard(sd(1, hard = 9, works = listOf(SinceWork("Run", 30, 4, phone = true)))))
        assertTrue(DaysSince.isWalk(sd(1, works = listOf(SinceWork("Hike", 90, 2)))))
        assertFalse(DaysSince.isWalk(sd(1, works = listOf(SinceWork("Walk", 59, 2)))))
        assertTrue(DaysSince.isStrength(sd(1, works = listOf(SinceWork("Weights", 40, 2)))))
        assertFalse(DaysSince.isStrength(sd(1, works = listOf(SinceWork("Strength", 40, 2, phone = true)))))
        assertTrue(DaysSince.isNight(sd(1, asleep = 450)))
        assertFalse(DaysSince.isNight(sd(1, asleep = null)))
    }

    // ---------------------------------------------------------------- S6 best hour

    private val forecast = """
        {"latitude":12.25,"longitude":56.75,"utc_offset_seconds":3600,
         "hourly":{"time":["2026-12-06T06:00","2026-12-06T07:00","2026-12-06T16:00","2026-12-06T17:00"],
                   "temperature_2m":[10.5,12.0,null,14.0],"apparent_temperature":[9.0,11.5,13.0,null],
                   "relative_humidity_2m":[80,75,60,65],"uv_index":[0.0,0.4,1.2,0.0],"precipitation_probability":[5,10,40,null]},
         "daily":{"time":["2026-12-06"],"sunrise":["2026-12-06T07:10"],"sunset":["2026-12-06T16:50"]}}
    """.trimIndent()
    private val air = """{"hourly":{"time":["2026-12-06T07:00","2026-12-06T16:00","2026-12-06T17:00"],"us_aqi":[42,null,130]}}"""

    @Test fun parseReadsOpenMeteosHoursInItsOffset() {
        val d = BestHour.parse(forecast, air, 5L, 12.25, 56.75)!!
        assertEquals(4, d.hours.size)
        val six = LocalDateTime.of(2026, 12, 6, 6, 0).toEpochSecond(ZoneOffset.ofHours(1)) * 1000L
        assertEquals(six, d.hours[0].t)
        assertEquals(6, d.hours[0].hour)
        assertEquals(listOf(true, false, false, true), d.hours.map { it.dark })
        assertNull(d.hours[2].tempC)
        assertEquals(13.0, d.hours[2].feelsC!!, 0.0)
        assertNull(d.hours[3].feelsC)
        assertEquals(listOf(null, 42.0, null, 130.0), d.hours.map { it.aqi })
        assertEquals(LocalDateTime.of(2026, 12, 6, 7, 10).toEpochSecond(ZoneOffset.ofHours(1)) * 1000L, d.sunrise)
        assertEquals(5L, d.at)
    }

    @Test fun parseWithoutAirOrWithBadReplies() {
        assertTrue(BestHour.parse(forecast, null, 0L, 0.0, 0.0)!!.hours.all { it.aqi == null })
        assertTrue(BestHour.parse(forecast, "not json", 0L, 0.0, 0.0)!!.hours.all { it.aqi == null })
        assertNull(BestHour.parse("not json", air, 0L, 0.0, 0.0))
        assertNull(BestHour.parse("""{"daily":{}}""", air, 0L, 0.0, 0.0))
        assertNull(BestHour.parse(null, air, 0L, 0.0, 0.0))
    }

    @Test fun urlsSendOnlyTheRoundedPlace() {
        val u = BestHour.url(12.3456, 65.4321)
        assertTrue(u.startsWith("https://api.open-meteo.com/v1/forecast?latitude=12.35&longitude=65.43&"))
        assertTrue(BestHour.airUrl(-12.3456, 65.4321).startsWith("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=-12.35&longitude=65.43&"))
    }

    private fun wh(h: Int, feels: Double?, uv: Double? = null, aqi: Double? = null, rain: Double? = null, dark: Boolean = false) =
        WxHour(at(day, h), h, feels, feels, null, uv, rain, aqi, dark)

    /** 05-09 cool (inside), 10-15 hot (outside), 16-20 mild with dark from 17. */
    private val wx = WxDay(at(day, 4), 12.25, 56.75, (0..23).map { h ->
        when (h) {
            in 5..9 -> wh(h, 9.0 + h)
            in 10..15 -> wh(h, 33.0)
            16 -> wh(h, 21.0); 17 -> wh(h, 20.0, dark = true); 18 -> wh(h, 19.0, dark = true); 19 -> wh(h, 18.0, dark = true); 20 -> wh(h, 17.0, dark = true)
            else -> wh(h, 15.0, dark = true)
        }
    }, at(day, 7), at(day, 17))

    @Test fun theTwoBestWindowsInsideTheLimits() {
        val w = BestHour.windows(wx, at(day, 5), OutLimits())
        assertEquals(2, w.size)
        assertEquals(at(day, 16) to at(day, 18), w[0].from to w[0].to)
        assertTrue(w[0].inside)
        assertEquals("21 °C", w[0].reason)
        assertEquals(at(day, 8) to at(day, 10), w[1].from to w[1].to)
        assertEquals(at(day, 5) to at(day, 10), BestHour.runOf(wx, at(day, 5), OutLimits(), w[1]))
    }

    @Test fun windowsStartNowAndEndBy21() {
        val w = BestHour.windows(wx, at(day, 19, 50), OutLimits())
        assertEquals(1, w.size)
        assertEquals(at(day, 20), w[0].from)
        assertEquals(at(day, 21), w[0].to)
        assertEquals("17 °C, dark", w[0].reason)
        assertTrue(BestHour.windows(wx, at(day, 20, 50), OutLimits()).isEmpty())
        assertEquals(at(day, 19, 30), BestHour.windows(wx, at(day, 19, 30), OutLimits())[0].from)
    }

    @Test fun noHourInsideGivesTheLeastBad() {
        val hot = wx.copy(hours = (0..23).map { if (it == 12) wh(it, 31.0, uv = 7.0) else wh(it, 36.0) })
        val w = BestHour.windows(hot, at(day, 5, 30), OutLimits()).single()
        assertFalse(w.inside)
        assertEquals(at(day, 12), w.from)
        assertEquals("31 °C, UV 7", w.reason)
        assertNull(BestHour.runOf(hot, at(day, 5, 30), OutLimits(), w))
    }

    @Test fun whatBreaksALimit() {
        val h = wh(12, 31.0, uv = 7.0, aqi = 120.0, rain = 40.0)
        assertEquals(listOf("feels 31 °C", "UV 7", "air poor", "rain 40 %"), BestHour.breaks(h, OutLimits()))
        assertTrue(BestHour.inside(h, OutLimits(feels = 32, uv = 8, aqi = 150, rain = 50)))
        assertTrue(BestHour.inside(wh(12, null), OutLimits()))
    }

    @Test fun airWords() {
        assertEquals(listOf("good", "moderate", "moderate", "poor", "poor", "very poor"), listOf(50.0, 51.0, 100.0, 101.0, 150.0, 151.0).map { BestHour.airWord(it) })
    }

    @Test fun theForecastCacheRoundTrips() {
        val d = BestHour.parse(forecast, air, 5L, 12.25, 56.75)!!
        assertEquals(d, WxDay.read(d.text()))
        assertEquals(wx, WxDay.read(wx.text()))
        assertNull(WxDay.read("garbage"))
        assertNull(WxDay.read(""))
    }

    // ---------------------------------------------------------------- T3 best slot

    @Test fun freeGapsBetweenEvents() {
        val ev = listOf(at(day, 9) to at(day, 10), at(day, 9, 30) to at(day, 11), at(day, 13) to at(day, 13, 20), at(day, 6) to at(day, 7), at(day, 22) to at(day, 23))
        assertEquals(
            listOf(at(day, 8) to at(day, 9), at(day, 11) to at(day, 13), at(day, 13, 20) to at(day, 21)),
            BestSlot.gaps(ev, at(day, 8), at(day, 21)),
        )
        assertEquals(listOf(at(day, 8) to at(day, 9), at(day, 11) to at(day, 13)), BestSlot.gaps(ev + (at(day, 13, 40) to at(day, 23)), at(day, 8), at(day, 21)))
        assertEquals(listOf(at(day, 8) to at(day, 21)), BestSlot.gaps(emptyList(), at(day, 8), at(day, 21)))
    }

    @Test fun withoutAForecastTheLongestGapsFirstQuarter() {
        val gaps = listOf(at(day, 8) to at(day, 9), at(day, 13, 20) to at(day, 21))
        val s = BestSlot.pick(gaps, null, OutLimits(), null, null)!!
        assertEquals(at(day, 13, 30) to at(day, 14, 15), s.from to s.to)
        assertEquals("free, no forecast", s.reason)
        val short = BestSlot.pick(listOf(at(day, 8, 10) to at(day, 8, 50)), null, OutLimits(), null, null)!!
        assertEquals(at(day, 8, 15) to at(day, 8, 50), short.from to short.to)
        assertNull(BestSlot.pick(listOf(at(day, 8, 10) to at(day, 8, 40)), null, OutLimits(), null, null))
    }

    @Test fun withAForecastTheNicestHourInDaylight() {
        val f = wx.copy(hours = (0..23).map { if (it == 18) wh(it, 22.0, aqi = 30.0) else wh(it, 35.0) })
        val gaps = listOf(at(day, 8) to at(day, 21))
        val s = BestSlot.pick(gaps, f, OutLimits(), at(day, 7), at(day, 19))!!
        assertEquals(at(day, 18) to at(day, 18, 45), s.from to s.to)
        assertEquals("Walk 18:00 to 18:45: free, 22 °C, air good.", BestSlot.words(s, z))
        assertNull(BestSlot.pick(gaps, f, OutLimits(), at(day, 7), at(day, 18, 30)))
        assertNull(BestSlot.pick(gaps, f, OutLimits(feels = 20), null, null))
    }

    // ---------------------------------------------------------------- U3 promises

    private fun pr(kind: PromiseKind, h: Int, m: Int = 0, d: LocalDate = day, kept: Boolean? = null) = Promise(d, kind, h * 60 + m, 1L, kept)

    @Test fun aBedtimeAfterMidnightIsTheNextDay() {
        assertEquals(at(day.plusDays(1), 0, 30), Promises.at(pr(PromiseKind.BED, 0, 30), z))
        assertEquals(at(day, 23), Promises.at(pr(PromiseKind.BED, 23), z))
        assertEquals(at(day, 7, 30), Promises.at(pr(PromiseKind.WALK, 7, 30), z))
    }

    @Test fun walkCheckedByBandSteps() {
        val p = pr(PromiseKind.WALK, 7, 30)
        val steps = IntArray(1440).also { for (i in 7 * 60 + 15 until 8 * 60 + 15) it[i] = 20 }
        assertEquals(PromiseCheck.Done(true, "1,200 band steps from 07:15 to 08:15"), Promises.checkWalk(p, steps, at(day, 12), start, at(day, 12), z))
        val few = IntArray(1440).also { for (i in 7 * 60 + 15 until 8 * 60 + 15) it[i] = 10 }
        assertEquals(PromiseCheck.Done(false, "600 band steps from 07:15 to 08:15"), Promises.checkWalk(p, few, at(day, 12), start, at(day, 12), z))
        assertEquals(PromiseCheck.Wait("Checked after 08:15"), Promises.checkWalk(p, steps, at(day, 12), start, at(day, 8), z))
        assertEquals(PromiseCheck.Wait("Waiting for the band's steps to sync"), Promises.checkWalk(p, steps, at(day, 8), start, at(day, 9), z))
        assertEquals(PromiseCheck.Done(false, "no band steps for that hour"), Promises.checkWalk(p, null, null, start, at(day.plusDays(3), 9), z))
    }

    @Test fun circuitCheckedWithinAnHour() {
        val p = pr(PromiseKind.CIRCUIT, 7)
        assertEquals(PromiseCheck.Done(true, "circuit started 07:40"), Promises.checkCircuit(p, listOf(at(day, 7, 40), at(day, 9)), at(day, 7, 50), z))
        assertEquals(PromiseCheck.Wait("Checked after 08:00"), Promises.checkCircuit(p, listOf(at(day, 9)), at(day, 7, 50), z))
        assertEquals(PromiseCheck.Done(false, "no circuit within an hour of 07:00"), Promises.checkCircuit(p, listOf(at(day, 9)), at(day, 8, 1), z))
    }

    @Test fun bedCheckedByTheBandsNight() {
        fun night(h: Int, m: Int, d: LocalDate = day) = Sleep(Instant.ofEpochMilli(at(d, h, m)), Instant.ofEpochMilli(at(day.plusDays(1), 6, 30)), 400)
        val p = pr(PromiseKind.BED, 23)
        val morning = at(day.plusDays(1), 12, 5)
        assertEquals(PromiseCheck.Done(true, "in bed 23:10 by your band"), Promises.checkBed(p, night(23, 10), morning, z))
        assertEquals(PromiseCheck.Done(false, "in bed 23:20 by your band"), Promises.checkBed(p, night(23, 20), morning, z))
        assertEquals(PromiseCheck.Wait("Checked tomorrow morning"), Promises.checkBed(p, night(23, 10), at(day.plusDays(1), 7), z))
        assertEquals(PromiseCheck.Wait("Waiting for the band's night to sync"), Promises.checkBed(p, null, morning, z))
        assertEquals(PromiseCheck.Done(false, "no night from the band"), Promises.checkBed(p, null, morning + 49 * hour, z))
        assertEquals(PromiseCheck.Done(true, "in bed 00:40 by your band"), Promises.checkBed(pr(PromiseKind.BED, 0, 30), night(0, 40, day.plusDays(1)), morning, z))
    }

    @Test fun onePromiseADay() {
        val a = pr(PromiseKind.WALK, 7, d = day.minusDays(1), kept = true)
        val b = pr(PromiseKind.WALK, 7, d = day)
        val c = pr(PromiseKind.BED, 23, d = day)
        assertEquals(listOf(a, c), Promises.make(listOf(b, a), c))
        val checked = b.copy(kept = false)
        assertEquals(listOf(a, checked), Promises.make(listOf(a, checked), c))
    }

    @Test fun keptRateOverTheLast30Checked() {
        val l = listOf(pr(PromiseKind.WALK, 7, d = day.minusDays(3), kept = true), pr(PromiseKind.WALK, 7, d = day.minusDays(2), kept = false),
            pr(PromiseKind.WALK, 7, d = day.minusDays(1), kept = true), pr(PromiseKind.WALK, 7, d = day))
        assertEquals(2 to 3, Promises.rate(l))
        val many = (1..35).map { pr(PromiseKind.WALK, 7, d = day.minusDays(it.toLong()), kept = it <= 5 || it > 30) }.sortedBy { it.date }
        assertEquals(5 to 30, Promises.rate(many))
        assertEquals(0 to 0, Promises.rate(emptyList()))
    }

    @Test fun promiseLinesRoundTrip() {
        val p = Promise(day, PromiseKind.BED, 23 * 60, 9L, false, "in bed 23:20, by your band")
        assertEquals(p.copy(detail = "in bed 23:20; by your band"), Promise.parse(p.line()))
        val open = Promise(day, PromiseKind.CIRCUIT, 420, 9L)
        assertEquals(open, Promise.parse(open.line()))
        assertNull(Promise.parse("2026-11-20,swim,420,9"))
        assertNull(Promise.parse("garbage"))
        assertEquals("in bed by 23:00", p.words)
        assertEquals("circuit at 07:00", open.words)
    }

    @Test fun bedtimeChoicesAroundTheUsualBedtime() {
        assertEquals(listOf(22 * 60, 22 * 60 + 30, 23 * 60, 23 * 60 + 30, 0), Promises.choices(PromiseKind.BED, 23 * 60 + 10))
        assertEquals(listOf(22 * 60, 22 * 60 + 30, 23 * 60, 23 * 60 + 30, 0), Promises.choices(PromiseKind.BED, null))
        assertEquals(listOf(22 * 60 + 30, 23 * 60, 23 * 60 + 30, 0, 30), Promises.choices(PromiseKind.BED, 23 * 60 + 50))
        assertEquals(5, Promises.choices(PromiseKind.WALK, null).size)
    }

    // ---------------------------------------------------------------- U4 the floor

    @Test fun aDayAgainstTheFloor() {
        val cfg = FloorCfg()
        assertEquals(FloorDay(day.minusDays(1), 3120, 0, 400, false, listOf("3,120 of 4,000 steps")), Floor.day(day.minusDays(1), day, 3120, 0, 400, cfg))
        assertEquals(true, Floor.day(day.minusDays(1), day, 5000, 0, 400, cfg).met)
        assertNull(Floor.day(day.minusDays(1), day, null, 0, 400, cfg).met)
        assertEquals(false, Floor.day(day.minusDays(1), day, null, 0, 300, cfg).met)
        assertNull(Floor.day(day, day, 3120, 0, 400, cfg).met)
        assertEquals(true, Floor.day(day, day, 4000, 0, 400, cfg).met)
        assertEquals(listOf("0 of 1 circuit"), Floor.day(day.minusDays(1), day, 5000, 0, 400, cfg.copy(circuits = 1)).short)
        assertEquals(true, Floor.day(day.minusDays(1), day, null, 0, null, FloorCfg(0, 0, 0)).met)
    }

    private fun fd(back: Int, met: Boolean?) = FloorDay(day.minusDays(back.toLong()), null, 0, null, met, emptyList())

    @Test fun neverMissTwiceLeadsAfterAMiss() {
        assertTrue(Floor.leads(listOf(fd(1, false), fd(0, null)), day))
        assertFalse(Floor.leads(listOf(fd(1, false), fd(0, true)), day))
        assertFalse(Floor.leads(listOf(fd(1, null), fd(0, null)), day))
        assertFalse(Floor.leads(listOf(fd(0, null)), day))
    }

    @Test fun floorDaysInARow() {
        assertEquals(3, Floor.run(listOf(fd(3, true), fd(2, true), fd(1, true), fd(0, null)), day))
        assertEquals(4, Floor.run(listOf(fd(3, true), fd(2, true), fd(1, true), fd(0, true)), day))
        assertEquals(1, Floor.run(listOf(fd(3, true), fd(2, false), fd(1, true), fd(0, null)), day))
        assertEquals(0, Floor.run(listOf(fd(1, null), fd(0, null)), day))
    }

    @Test fun floorWords() {
        assertEquals("4,000 steps, 6${nb}h in bed", Floor.words(FloorCfg())) // P-13: a whole hour has no "0 m"
        assertEquals("2 circuits", Floor.words(FloorCfg(0, 2, 0)))
        assertEquals("nothing set", Floor.words(FloorCfg(0, 0, 0)))
    }

    @Test fun floorLeadsOnTodayOnly() {
        val ui = UiState(out = OutUi(plans = PlansUi(ready = true, floor = listOf(fd(1, false), fd(0, null)))))
        assertTrue(floorLeads(ui))
        assertFalse(floorLeads(ui.copy(out = OutUi(plans = PlansUi(ready = false, floor = listOf(fd(1, false), fd(0, null)))))))
        assertFalse(floorLeads(UiState()))
    }

    // ---------------------------------------------------------------- U10 one notification a day

    @Test fun whatIsHeld() {
        assertFalse(OneADayRules.held(false, "brief"))
        assertTrue(OneADayRules.held(true, "brief"))
        assertTrue(OneADayRules.held(true, "remind"))
        assertTrue(OneADayRules.held(true, Nudges.CH_STILL))
        assertTrue(OneADayRules.held(true, Nudges.CH_NUDGE))
        assertTrue(OneADayRules.held(true, "tilt"))
        assertFalse(OneADayRules.held(true, Nudges.CH_HEART))
        assertFalse(OneADayRules.held(true, "wake"))
        assertFalse(OneADayRules.held(true, Nudges.CH_SAFETY))
        assertFalse(OneADayRules.held(true, "slot"))
        assertFalse(OneADayRules.held(true, "oneaday"))
        assertFalse(OneADayRules.held(true, null))
    }

    @Test fun theOnePick() {
        assertEquals("Fix this for your data" to "Charge the band", OneADayRules.pick("Charge the band", "walk at 07:30", "A calm day"))
        assertEquals("Today's promise" to "walk at 07:30", OneADayRules.pick(" ", "walk at 07:30", "A calm day"))
        assertEquals("Today" to "A calm day", OneADayRules.pick(null, null, "A calm day"))
        assertNull(OneADayRules.pick(null, "", null))
    }

    @Test fun theNextSend() {
        assertEquals(at(day, 8), OneADayRules.nextAt(at(day, 7), 480, z))
        assertEquals(at(day.plusDays(1), 8), OneADayRules.nextAt(at(day, 9), 480, z))
        assertEquals(at(day.plusDays(1), 8), OneADayRules.nextAt(at(day, 8), 480, z))
    }

    // ---------------------------------------------------------------- settings and words

    @Test fun settingsReadTheirDefaults() {
        assertEquals(OutLimits(30, 6, 100, 30), PlanKeys.limits(OutUi()))
        assertEquals(OutLimits(28, 6, 100, 30), PlanKeys.limits(OutUi(prefs = mapOf(PlanKeys.S6_FEELS to "28"))))
        assertEquals(FloorCfg(4000, 0, 360), PlanKeys.floor(OutUi()))
        assertEquals(3, PlanKeys.sinceLimit(OutUi(), SinceKind.NIGHT))
        assertEquals(4, PlanKeys.sinceLimit(OutUi(prefs = mapOf("s4.night" to "4")), SinceKind.NIGHT))
        assertEquals(7, PlanKeys.sinceLimit(OutUi(), SinceKind.HARD))
    }

    @Test fun plainWords() {
        val texts = listOf(PlansText.PRIVACY, Spikes.HOW) + SinceKind.entries.map { it.how } + Spikes.CAUSES
        for (t in texts) {
            assertFalse(t, t.contains('!'))
            // game words stay out (PRO LOOK); person words are the open-source export scan's job
            assertFalse(t, Regex("\\b(score|level|points)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
        assertTrue(PlansText.PRIVACY.contains("api.open-meteo.com"))
        assertTrue(PlansText.PRIVACY.contains("air-quality-api.open-meteo.com"))
        assertNotNull(PromiseKind.of("bed"))
    }
}
