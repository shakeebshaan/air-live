package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 4.1a: the merge, the gaps, the ranges, the envelope, the stats, the live store, the minute files and today's origins. Made-up numbers only. */
class HeartDayTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 10)
    private val start: Long = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun ms(min: Int, sec: Int = 0) = start + min * 60_000L + sec * 1000L

    /** Health Connect minutes with [hr] per minute (0 = none) and [n] readings each. */
    private fun hc(hr: Map<Int, Int>, n: Int? = 6): Minutes {
        val size = 1440
        val a = IntArray(size) { hr[it] ?: 0 }
        return Minutes(day, a, IntArray(size), a.copyOf(), a.copyOf(), n?.let { k -> IntArray(size) { if (a[it] > 0) k else 0 } })
    }

    /** Live seconds: [bpm] for every second of minutes [from] until [to]. */
    private fun live(from: Int, to: Int, bpm: (Int) -> Int): ByteArray {
        val b = ByteArray(1440 * 60)
        for (s in from * 60 until to * 60) b[s] = bpm(s).toByte()
        return b
    }

    // ---------------------------------------------------------------- merge

    @Test fun denserSourceWinsAMinuteAndTheTwoAreNeverAveraged() {
        // minute 600: live has 60 readings at 100, synced has 6 at 80 -> live 100 (not 90)
        // minute 601: live has 3 readings at 120, synced has 6 at 70 -> synced 70
        val lv = ByteArray(1440 * 60)
        for (s in 600 * 60 until 601 * 60) lv[s] = 100
        for (s in 601 * 60 until 601 * 60 + 3) lv[s] = 120
        val d = HeartMerge.merge(day, zone, lv, hc(mapOf(600 to 80, 601 to 70)), Instant.ofEpochMilli(ms(700)), ms(800))
        assertEquals(100, d.bpm[600]); assertEquals(HrSrc.LIVE, d.srcAt(600))
        assertEquals(70, d.bpm[601]); assertEquals(HrSrc.SYNCED, d.srcAt(601))
    }

    @Test fun liveWinsATieAndOldFilesCountAsOneReading() {
        val lv = ByteArray(1440 * 60).also { it[300 * 60] = 90 }
        val d = HeartMerge.merge(day, zone, lv, hc(mapOf(300 to 60), n = null), null, ms(400))
        assertEquals(90, d.bpm[300]); assertEquals(HrSrc.LIVE, d.srcAt(300))
    }

    @Test fun liveMinuteKeepsItsLowAndHigh() {
        val lv = live(10, 11) { s -> 70 + s % 7 }
        val d = HeartMerge.merge(day, zone, lv, null, null, ms(20))
        assertEquals(70, d.lo[10]); assertEquals(76, d.hi[10])
        assertEquals(73, d.bpm[10])
    }

    @Test fun nothingAfterNowCounts() {
        val d = HeartMerge.merge(day, zone, null, hc((0 until 1440).associateWith { 60 }), null, ms(90))
        assertEquals(90, d.upTo)
        assertEquals(90, d.perMinute().size)
        assertTrue(d.gaps.isEmpty())
    }

    // ---------------------------------------------------------------- gaps

    @Test fun holesUnderThreeMinutesAreJoinedLongerOnesAreGapsWithTheirReason() {
        val hr = (0 until 600).associateWith { 60 } - setOf(100, 101) - (200 until 260).toSet()
        val newest = Instant.ofEpochMilli(ms(599))
        val d = HeartMerge.merge(day, zone, null, hc(hr), newest, ms(700))
        assertEquals(2, d.gaps.size)
        assertEquals(HrGap(ms(200), ms(260), GapWhy.BAND_OFF), d.gaps[0])
        // after the newest synced reading: not synced yet
        assertEquals(HrGap(ms(600), ms(700), GapWhy.NOT_SYNCED), d.gaps[1])
    }

    @Test fun aDayWithNothingSyncedIsOneNotSyncedGap() {
        val d = HeartMerge.merge(day, zone, null, null, null, ms(1320))
        assertEquals(listOf(HrGap(ms(0), ms(1320), GapWhy.NOT_SYNCED)), d.gaps)
        assertFalse(d.has())
    }

    @Test fun liveFillsTheNotSyncedEnd() {
        val hr = (0 until 600).associateWith { 60 }
        val d = HeartMerge.merge(day, zone, live(600, 640) { 95 }, hc(hr), Instant.ofEpochMilli(ms(599)), ms(640))
        assertTrue(d.gaps.isEmpty())
        assertEquals(40, d.count(HrSrc.LIVE)); assertEquals(600, d.count(HrSrc.SYNCED))
    }

    // ---------------------------------------------------------------- ranges

    @Test fun windowsForEveryChip() {
        val now = ms(19 * 60 + 30)
        val w = { r: HrRange -> HrRanges.window(HrPick(r), now, zone) }
        assertEquals(now - 180_000L to now, w(HrRange.LIVE).let { it.fromMs to it.toMs })
        assertEquals(now - 3_600_000L to now, w(HrRange.H1).let { it.fromMs to it.toMs })
        assertEquals(now - 21_600_000L to now, w(HrRange.H6).let { it.fromMs to it.toMs })
        assertEquals(listOf(day), w(HrRange.DAY).days)
        assertEquals(start to start + 86_400_000L, w(HrRange.DAY).let { it.fromMs to it.toMs })
        assertEquals((4 downTo 0).map { day.minusDays(it.toLong()) }, w(HrRange.D5).days)
        assertEquals(3, w(HrRange.D3).days.size); assertEquals(7, w(HrRange.D7).days.size); assertEquals(30, w(HrRange.D30).days.size)
        assertEquals(20 * 60_000L, w(HrRange.DAY).binMs)
        assertEquals(2 * 3_600_000L, w(HrRange.D5).binMs)
        // 60 to 90 bars for the others
        for (r in listOf(HrRange.LIVE, HrRange.H1, HrRange.H6, HrRange.D3, HrRange.D7, HrRange.D30)) {
            val x = w(r); val bars = x.spanMs / x.binMs
            assertTrue("$r $bars", bars in 60..90)
        }
    }

    @Test fun customRangeAndItsSteps() {
        val now = ms(600)
        val p = HrPick(HrRange.CUSTOM, from = day.minusDays(9), to = day.minusDays(5))
        val w = HrRanges.window(p, now, zone)
        assertEquals(5, w.days.size)
        assertTrue(w.spanMs / w.binMs in 40..100)
        val back = HrRanges.step(p, -1, day, day.minusDays(40))
        assertEquals(day.minusDays(14) to day.minusDays(10), back.from to back.to)
        val fwd = HrRanges.step(p, 1, day, null)
        assertEquals(day.minusDays(4) to day, fwd.from to fwd.to)
        // forward stops at today, back at the first day held
        assertEquals(fwd, HrRanges.step(fwd, 1, day, null))
        assertFalse(HrRanges.canForward(fwd, day))
        // back is allowed while the new range still reaches the first day held
        assertEquals(day.minusDays(10), HrRanges.step(p, -1, day, day.minusDays(12)).to)
        assertEquals(p, HrRanges.step(p, -1, day, day.minusDays(9)))
    }

    @Test fun stepsBackAndForward() {
        val p = HrPick(HrRange.D5)
        val back = HrRanges.step(p, -1, day, null)
        assertEquals(1, back.back)
        assertEquals(day.minusDays(5), HrRanges.window(back, ms(100), zone).days.last())
        assertEquals(p, HrRanges.step(p, 1, day, null))
        assertTrue(HrRanges.canForward(back, day))
        assertEquals(p, HrRanges.step(back, 1, day, null))
        // not back past the first day held
        assertEquals(p, HrRanges.step(p, -1, day, day.minusDays(2)))
    }

    @Test fun niceBins() {
        assertEquals(5 * 60_000L, HrRanges.niceBin(4 * 60_000L))
        assertEquals(1440 * 60_000L, HrRanges.niceBin(1000 * 60_000L))
        assertEquals(2 * 86_400_000L, HrRanges.niceBin(2 * 86_400_000L - 5))
        assertEquals(14 * 86_400_000L, HrRanges.niceBin(13 * 86_400_000L + 5))
    }

    // ---------------------------------------------------------------- series, bins, stats

    private fun dayOf(hr: Map<Int, Int>, lv: ByteArray? = null) = HeartMerge.merge(day, zone, lv, hc(hr), Instant.ofEpochMilli(ms(1439)), ms(1440))

    @Test fun minuteSeriesBinsAndStats() {
        val hr = (0 until 1440).associateWith { 60 + (it % 60) / 6 } + mapOf(400 to 150, 401 to 151) - (700 until 760).toSet()
        val d = dayOf(hr)
        val w = HrRanges.window(HrPick(HrRange.DAY), ms(1439), zone)
        val v = HrLoad.view(HrPick(HrRange.DAY), ms(1439), zone, Zones(35, 58), { if (it == day) d else null }, 58 to day)
        assertEquals(1440, v.min.size)
        assertTrue(v.min.v[700].isNaN())
        assertTrue(v.min.gapBefore[760])
        assertFalse(v.min.gapBefore[401])
        assertEquals(72, v.bins.size)
        assertEquals(151f, v.bins.hi[20]) // 400-419
        assertTrue(v.bins.mean[35].isNaN()) // 700-719
        assertEquals(151, v.stats.high); assertEquals(ms(401), v.stats.highAt)
        assertEquals(60, v.stats.low); assertEquals(ms(0), v.stats.lowAt)
        assertEquals(1380, v.stats.points)
        assertEquals(23.0, v.stats.hours, 0.001)
        // the two high minutes are the only ones in a zone
        val z = Zones(35, 58)
        assertEquals(z.zoneOf(151), (0..5).first { v.stats.zones!![it] > 0 && it > 0 })
        assertEquals(1380, v.stats.zones!!.sum())
        assertEquals(listOf(HrGap(ms(700), ms(760), GapWhy.BAND_OFF)), v.gaps)
        assertEquals(w, v.win)
        assertEquals(58 to day, v.rest)
    }

    @Test fun overlayDaysForTwoToSevenDays() {
        val days = (0..4).associate { b -> day.minusDays(b.toLong()) to HeartMerge.merge(day.minusDays(b.toLong()), zone, null, Minutes(day.minusDays(b.toLong()), IntArray(1440) { 60 + b }, IntArray(1440)), null, ms(1440)) }
        val v = HrLoad.view(HrPick(HrRange.D5), ms(1440) - 1, zone, null, { days[it] }, null)
        assertEquals(5, v.days.size)
        assertTrue(v.days.last().today)
        assertEquals(64f, v.days.first().series.v[0]) // the oldest day
        assertEquals(1440, v.days.first().series.size)
        assertEquals(5 * 1440, v.min.size)
        val v30 = HrLoad.view(HrPick(HrRange.D30), ms(1440) - 1, zone, null, { days[it] }, null)
        assertTrue(v30.days.isEmpty())
        assertEquals(43_200, v30.min.size)
    }

    @Test fun secondsWhereLiveElseTheSyncedMinute() {
        val hr = (0 until 1440).associateWith { 62 }
        val d = dayOf(hr, live(600, 602) { s -> 90 + s % 3 })
        val v = HrLoad.view(HrPick(HrRange.DAY), ms(1439), zone, null, { d }, null)
        val f = v.fine!!
        assertEquals(1000L, f.stepMs)
        assertEquals(90f + (600 * 60) % 3, f.v[600 * 60])
        assertEquals(HrSrc.LIVE.ordinal.toByte(), f.src[600 * 60])
        assertEquals(62f, f.v[300 * 60])
        assertEquals(HrSrc.SYNCED.ordinal.toByte(), f.src[300 * 60])
    }

    @Test fun threeMinuteChipReadsTheLastSecondsAndItsGaps() {
        val secs = IntArray(180) { if (it < 100) 0 else 80 + it % 5 }
        val v = HrLoad.view(HrPick(HrRange.LIVE), ms(600), zone, null, { null }, null, secs)
        assertEquals(80, v.stats.points)
        assertEquals(1000L, v.stats.stepMs)
        assertEquals(ms(600), v.lastAt)
        assertEquals(60, v.bins.size)
    }

    // ---------------------------------------------------------------- envelope

    @Test fun envelopeKeepsFirstLowHighLastPerColumnInOrder() {
        val v = floatArrayOf(5f, 1f, 9f, 4f, 7f, 8f, Float.NaN, 6f)
        val s = HrSeries(0L, 10L, v, v, v, ByteArray(v.size), HrSeries.gapFlags(v, 10L, 1000L))
        val out = FloatArray(2 * HrEnvelope.W)
        val n = HrEnvelope.build(s, 0.0, 80.0, 2, out)
        assertEquals(2, n)
        // column 0: points 0..3 (5, 1, 9, 4): first 5, low 1 before high 9, last 4
        assertArrayEquals(floatArrayOf(5f, 1f, 9f, 4f), out.copyOfRange(0, 4), 0f)
        // column 1: points 4..7 (7, 8, -, 6): first 7, high 8 comes before low 6 -> 8 then 6
        assertArrayEquals(floatArrayOf(7f, 8f, 6f, 6f), out.copyOfRange(5, 9), 0f)
    }

    @Test fun envelopeMarksWhereAGapEndsAndLeavesEmptyColumnsEmpty() {
        val v = FloatArray(1440) { if (it in 100 until 300) Float.NaN else 60f }
        val s = HrSeries(0L, 60_000L, v, v, v, ByteArray(v.size), HrSeries.gapFlags(v, 60_000L))
        val out = FloatArray(1440 * HrEnvelope.W)
        HrEnvelope.build(s, 0.0, 1440 * 60_000.0, 1440, out)
        assertTrue(out[150 * HrEnvelope.W].isNaN())
        assertEquals(1f, out[300 * HrEnvelope.W + 4])
        assertTrue(out[299 * HrEnvelope.W + 4].isNaN())
        assertEquals(0f, out[301 * HrEnvelope.W + 4])
    }

    @Test fun envelopeOfThirtyDaysIsFastEnoughForEveryFrame() {
        val n = 43_200
        val v = FloatArray(n) { 60f + (it % 97) * 0.5f }
        val s = HrSeries(0L, 60_000L, v, v, v, ByteArray(n), HrSeries.gapFlags(v, 60_000L))
        val out = FloatArray(1000 * HrEnvelope.W)
        repeat(50) { HrEnvelope.build(s, 0.0, n * 60_000.0, 1000, out) } // warm-up
        val t0 = System.nanoTime()
        repeat(200) { HrEnvelope.build(s, 0.0, n * 60_000.0, 1000, out) }
        val each = (System.nanoTime() - t0) / 200 / 1e6
        println("ENVELOPE 43200 points -> 1000 columns: %.3f ms per frame (JVM on this PC)".format(each))
        assertTrue("$each ms", each < 4.0)
        // every column covers 43.2 points: its low and high are the true extremes
        assertEquals(v.copyOfRange(0, 43).min(), minOf(out[1], out[2]))
    }

    @Test fun indexNearFindsTheClosestReading() {
        val v = floatArrayOf(60f, Float.NaN, 62f)
        val s = HrSeries(0L, 1000L, v, v, v, ByteArray(3), BooleanArray(3))
        assertEquals(2, HrEnvelope.indexNear(s, 1600.0))
        assertEquals(0, HrEnvelope.indexNear(s, 100.0))
        assertNull(HrEnvelope.indexNear(HrSeries.empty(0L, 1000L), 0.0))
    }

    // ---------------------------------------------------------------- the live store

    @Test fun liveStoreKeepsSecondsAcrossAStartAndDeletes() {
        val dir = tmp.newFolder("liveheart")
        val a = LiveHeartStore(dir, zone)
        a.onBpm(ms(600, 5), 88)
        a.onBpm(ms(600, 6), 300) // out of range: dropped
        a.onBpm(ms(600, 6), 20) // out of range: dropped
        a.onBpm(ms(601, 0), 91)
        a.flush()
        val b = LiveHeartStore(dir, zone)
        val secs = b.seconds(day)!!
        assertEquals(88, secs[600 * 60 + 5].toInt() and 0xFF)
        assertEquals(91, secs[601 * 60].toInt() and 0xFF)
        assertEquals(0, secs[600 * 60 + 6].toInt())
        val last = b.last(ms(601, 0), 180)
        assertEquals(91, last[179]); assertEquals(88, last[179 - 55])
        assertEquals(listOf(day), b.days())
        // a new day opens a new file and writes the old one
        b.onBpm(ms(1440 + 10), 70)
        b.flush()
        assertEquals(listOf(day, day.plusDays(1)), LiveHeartStore(dir, zone).days())
        b.deleteBefore(day.plusDays(1))
        assertEquals(listOf(day.plusDays(1)), b.days())
        b.deleteAll()
        assertTrue(b.days().isEmpty())
        assertNull(b.seconds(day.plusDays(1)))
    }

    @Test fun liveStoreFeedsTheMerge() {
        val dir = tmp.newFolder("liveheart2")
        val st = LiveHeartStore(dir, zone)
        for (s in 0 until 120) st.onBpm(ms(500) + s * 1000L, 100 + s % 4)
        val d = HeartMerge.merge(day, zone, st.seconds(day), null, null, ms(600))
        assertEquals(2, d.count(HrSrc.LIVE))
        assertNotNull(d.secs)
        assertEquals(listOf(HrGap(ms(0), ms(500), GapWhy.NOT_SYNCED), HrGap(ms(502), ms(600), GapWhy.NOT_SYNCED)), d.gaps)
    }

    // ---------------------------------------------------------------- minute files, today's origins, resting

    @Test fun minuteFilesKeepTheirReadingCountsAndStillReadFormatTwo() {
        val f = tmp.newFile("m.bin")
        val m = Minutes(day, IntArray(1440) { if (it == 5) 70 else 0 }, IntArray(1440), IntArray(1440), IntArray(1440), IntArray(1440) { if (it == 5) 12 else 0 })
        m.write(f)
        val r = Minutes.read(f, day)!!
        assertEquals(12, r.n!![5]); assertEquals(70, r.hr[5])
        val old = Minutes(day, IntArray(1440) { 66 }, IntArray(1440), IntArray(1440) { 60 }, IntArray(1440) { 70 })
        old.write(f)
        val r2 = Minutes.read(f, day)!!
        assertNull(r2.n); assertEquals(60, r2.lo!![0])
        // Minutes.of counts the readings in each minute
        val rows = listOf(0, 10, 20, 70).map { s -> HcRow(Kind.HEART_RATE, "x", Instant.ofEpochMilli(ms(0, s)), Instant.ofEpochMilli(ms(0, s)), 60.0 + s) }
        val of = Minutes.of(day, zone, rows, emptyList())
        assertEquals(3, of.n!![0]); assertEquals(1, of.n!![1])
    }

    @Test fun todaysOriginsCountEveryAppAndNameTheBand() {
        val t = Instant.ofEpochMilli(ms(600))
        val band = "com.fitbit.FitbitMobile"
        val phone = "com.example.phonesteps"
        val rows = List(5) { HcRow(Kind.HEART_RATE, band, t.plusSeconds(it * 10L), t.plusSeconds(it * 10L), 70.0) } +
            HcRow(Kind.STEPS, band, t, t.plusSeconds(60), 40.0) +
            List(3) { HcRow(Kind.STEPS, phone, t, t.plusSeconds(60), 30.0) } +
            HcRow(Kind.RESTING_HR, band, t.minusSeconds(86_400 * 2), t.minusSeconds(86_400 * 2), 57.0)
        val d = BandHistory.summarize(rows, Instant.ofEpochMilli(start), Instant.ofEpochMilli(ms(700)))
        assertEquals(band, d.source)
        assertEquals(mapOf(Kind.STEPS to 1, Kind.HEART_RATE to 5), d.originsToday[band])
        assertEquals(mapOf(Kind.STEPS to 3), d.originsToday[phone])
        assertEquals(listOf(band, phone), d.originsToday.keys.toList())
        assertEquals(t.plusSeconds(40), d.hrNewest)
        // critic C-29 (round 2): a resting rate from two days ago is not today's; its record's time stays known
        assertNull(d.restingHr)
        assertEquals(t.minusSeconds(86_400 * 2), d.restAt)
        assertTrue(BandHistory.isBand(band))
        assertFalse(BandHistory.isBand(phone))
    }

    @Test fun restingIsTheDaysOwnElseTheNewestBeforeItWithItsDay() {
        val rests = mapOf(day.minusDays(3) to 59, day.minusDays(1) to 57)
        assertEquals(57 to day.minusDays(1), RestPick.pick(day, rests))
        assertEquals(59 to day.minusDays(3), RestPick.pick(day.minusDays(2), rests))
        assertNull(RestPick.pick(day.minusDays(5), rests))
        assertEquals("57 bpm · yesterday", RestPick.words(57 to day.minusDays(1), day))
        assertEquals("57 bpm", RestPick.words(57 to day, day))
        assertTrue(RestPick.words(59 to day.minusDays(3), day).startsWith("59 bpm · "))
    }

    @Test fun lastMinutesTitleFollowsTheData() {
        assertEquals("Last 12 seconds", lastWords(12))
        assertEquals("Last 2 minutes", lastWords(150))
        assertEquals("Last 3 minutes", lastWords(180))
    }

    @Test fun sleepAndRecordingsAreMarkedOnceAndCutToTheRange() {
        val night = Sleep(Instant.ofEpochMilli(ms(-60)), Instant.ofEpochMilli(ms(6 * 60 + 30)), 400)
        val again = Sleep(Instant.ofEpochMilli(ms(-50)), Instant.ofEpochMilli(ms(6 * 60 + 20)), 390)
        val run = SessionMeta(ms(18 * 60), ms(18 * 60 + 40), 5000.0, 2400)
        val marks = HrMark.of(listOf(again, night), listOf(run))
        assertEquals(listOf(MarkKind.SLEEP, MarkKind.SESSION), marks.map { it.kind })
        assertEquals(ms(-60), marks[0].fromMs)
        val d = HeartMerge.merge(day, zone, live(0, 60) { 60 }, null, null, ms(1439))
        val v = HrLoad.view(HrPick(HrRange.DAY), ms(1439), zone, null, { d }, null, null, marks)
        assertEquals(2, v.marks.size)
        assertEquals(start, v.marks[0].fromMs)
        assertEquals(ms(6 * 60 + 30), v.marks[0].toMs)
        val h1 = HrLoad.view(HrPick(HrRange.H1), ms(12 * 60), zone, null, { d }, null, null, marks)
        assertTrue(h1.marks.isEmpty())
    }
}
