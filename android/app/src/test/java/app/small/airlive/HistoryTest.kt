package app.small.airlive

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** 3.4: the whole-history read-back, change notes, rollups, the ridge's downsampling, back-dated scores, the frame meter. */
class HistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 6)

    /** A made-up Health Connect: records in every month from Mar 2024 on, except an empty Jul-Aug 2025. */
    private class FakeHc(val failAt: Set<YearMonth> = emptySet()) : MonthSource {
        val asked = ArrayList<YearMonth>()
        private val failed = HashSet<YearMonth>()
        override suspend fun month(m: YearMonth): MonthData {
            asked += m
            if (m in failAt && failed.add(m)) throw TooFast("rate limited")
            val has = !m.isBefore(YearMonth.of(2024, 3)) && m != YearMonth.of(2025, 7) && m != YearMonth.of(2025, 8)
            return MonthData(m, emptyList(), emptyList(), if (has) 100 + m.monthValue else 0)
        }
    }

    private fun fill(s0: FillState, src: MonthSource, months: Int, now: Long = 0L, saved: MutableList<FillState>? = null, kept: MutableList<YearMonth>? = null) =
        runBlocking { Backfill.run(s0, src, { kept?.add(it.month) }, { saved?.add(it) }, months, { now }) }

    @Test fun backfillReadsBackToTheOldestRecordAndStopsAfterThreeEmptyMonths() {
        val kept = ArrayList<YearMonth>()
        val s = fill(Backfill.start(today), FakeHc(), 1000, kept = kept)
        assertTrue(s.done)
        assertEquals(YearMonth.of(2024, 3), s.oldest)
        // Dec 2026 back to Mar 2024 is 34 months, then Feb, Jan 2024 and Dec 2023 are empty: 37 reads
        assertEquals(37, s.monthsRead)
        assertEquals(YearMonth.of(2023, 11), s.next)
        // two empty months inside the history do not end it
        assertTrue(YearMonth.of(2025, 6) in kept && YearMonth.of(2025, 9) in kept)
    }

    @Test fun backfillResumedFromItsSavedLineEqualsOneUninterruptedRun() {
        val whole = ArrayList<YearMonth>()
        val one = fill(Backfill.start(today), FakeHc(), 1000, kept = whole)
        // stopped after 7 months (the app closed), restarted from the line it saved
        val parts = ArrayList<YearMonth>()
        val saved = ArrayList<FillState>()
        fill(Backfill.start(today), FakeHc(), 7, saved = saved, kept = parts)
        val restored = FillState.parse(saved.last().line())!!
        assertEquals(saved.last(), restored)
        val two = fill(restored, FakeHc(), 1000, kept = parts)
        assertEquals(whole, parts)
        assertEquals(one, two)
    }

    @Test fun backfillWaitsAfterARateLimitAndBacksOffLonger() {
        val bad = YearMonth.of(2026, 9)
        val src = FakeHc(failAt = setOf(bad))
        val t0 = 1_000_000L
        val s1 = fill(Backfill.start(today), src, 1000, now = t0)
        assertFalse(s1.done)
        assertEquals(bad, s1.next)
        assertEquals(1, s1.tries)
        assertEquals(t0 + 30_000L, s1.waitUntil)
        // still waiting: nothing is read
        val n = src.asked.size
        val s2 = fill(s1, src, 1000, now = t0 + 10_000L)
        assertEquals(n, src.asked.size)
        assertEquals(s1, s2)
        // after the wait it carries on from the same month, and a read clears the back-off
        val s3 = fill(s1, src, 1000, now = t0 + 30_000L)
        assertTrue(s3.done)
        assertEquals(0, s3.tries)
        // each further rate limit doubles the wait, up to 15 minutes
        var s = s1
        val waits = (0 until 8).map { s = Backfill.afterTooFast(s, 0L); s.waitUntil }
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 480_000L, 900_000L, 900_000L, 900_000L, 900_000L), waits)
    }

    @Test fun changeNotesReReadTheirDaysAndAnExpiredTokenOrADeletionReadsThirtyDays() {
        val at = { d: LocalDate, h: Int -> d.atStartOfDay(zone).toInstant().plusSeconds(h * 3600L) }
        val night = HcChange.Upsert(at(today.minusDays(3), 23), at(today.minusDays(2), 7))
        val old = HcChange.Upsert(at(today.minusDays(400), 12), at(today.minusDays(400), 13))
        assertEquals(setOf(today.minusDays(3), today.minusDays(2), today.minusDays(400)), ChangePlan.days(listOf(night, old), false, today, zone))
        val thirty = (0L until 30L).map { today.minusDays(it) }.toSet()
        assertEquals(thirty, ChangePlan.days(emptyList(), true, today, zone))
        assertEquals(thirty, ChangePlan.days(listOf(HcChange.Delete), false, today, zone))
        assertEquals(thirty + today.minusDays(400), ChangePlan.days(listOf(HcChange.Delete, old), false, today, zone))
        // a record written ahead of today is read when that day comes, not now
        assertEquals(emptySet<LocalDate>(), ChangePlan.days(listOf(HcChange.Upsert(at(today.plusDays(2), 1), at(today.plusDays(2), 2))), false, today, zone))
    }

    @Test fun rollupsUpdatedForChangedDaysEqualRollupsBuiltFromScratch() {
        val steps = Sample34.series("steps")
        val store = RollupStore(tmp.root)
        store.rebuild(steps)
        // three days change (one in the gap gets a value, one loses its value, one changes)
        val v = steps.values.copyOf()
        val changed = listOf(Sample34.today.minusDays(5), Sample34.today.minusDays(615), Sample34.today.minusDays(900))
        v[steps.indexOf(changed[0])] = 31_000.0
        v[steps.indexOf(changed[1])] = 4_321.0
        v[steps.indexOf(changed[2])] = Double.NaN
        val after = SeriesData(steps.def, steps.first, v)
        store.update(after, changed)
        val fresh = RollupStore(tmp.newFolder())
        fresh.rebuild(after)
        for (level in Level.values()) assertEquals(fresh.get("steps", level), store.get("steps", level))
        // a week's mean, low and high are the days' own
        val wk = store.get("steps", Level.WEEK).first { it.start == Rollups.startOf(changed[0], Level.WEEK) }
        assertEquals(31_000.0, wk.hi, 0.0)
        // kept on disk and read back the same
        store.save()
        val again = RollupStore(tmp.root)
        again.load()
        for (level in Level.values()) assertEquals(store.get("steps", level), again.get("steps", level))
    }

    @Test fun downsamplingKeepsTwoPointsAColumnWithEveryPeakAndDip() {
        val rest = Sample34.series("rest")
        val v = rest.values.copyOf()
        v[200] = 97.0 // a made-up spike
        v[777] = 41.0 // and a dip
        val cols = 300
        val out = Decimate.minMax(v, 0, v.size, cols)
        assertEquals(cols * 2, out.size)
        val n = v.size
        for (c in 0 until cols) {
            val inCol = (0 until n).filter { ((it.toLong() * cols / n).toInt()) == c }.map { v[it] }.filter { !it.isNaN() }
            if (inCol.isEmpty()) { assertTrue(out[2 * c].isNaN() && out[2 * c + 1].isNaN()); continue }
            assertEquals(inCol.min().toFloat(), out[2 * c], 0f)
            assertEquals(inCol.max().toFloat(), out[2 * c + 1], 0f)
        }
        assertTrue(out.any { it == 97f })
        assertTrue(out.any { it == 41f })
        // the band-away gap stays a gap: a column wholly inside it has no points
        val gapCol = ((rest.indexOf(Sample34.today.minusDays(615)).toLong() * 2000 / n)).toInt()
        val fine = Decimate.minMax(v, 0, n, 2000)
        assertTrue(fine[2 * gapCol].isNaN())
        // into a buffer the view reuses: the same numbers, nothing new allocated
        val buf = FloatArray(4000) { 5f }
        assertTrue(Decimate.minMax(v, 0, n, cols, buf) === buf)
        assertArrayEquals(out, buf.copyOf(cols * 2), 0f)
        assertTrue(buf[cols * 2] == 5f)
    }

    @Test fun aBackDatedDayEqualsTheLiveScreenThatEveningAndSeesNothingAfterIt() {
        val d = Sample34.today.minusDays(1)
        val upTo = Sample34.days.filter { !it.date.isAfter(d) }
        val window = (0L..ScoreHistory.MIN_WINDOW).mapNotNull { k -> d.minusDays(k).let { day -> Sample34.minutes(day)?.let { day to it } } }.toMap()
        val live = Insights.compute(InsIn(upTo, window, ScoreHistory.endOf(d, Sample34.zone), Sample34.zone, Sample34.zones, 480))
        val back = ScoreHistory.pass(Sample34.days, Sample34::minutes, listOf(d), Sample34.zone, Sample34.zones, 480).getValue(d)
        assertEquals(live.readiness!!.score.toDouble(), back.getValue("readiness"), 0.0)
        assertEquals(live.sleepScore!!.score.toDouble(), back.getValue("sleepScore"), 0.0)
        assertEquals(live.stressScore!!.score.toDouble(), back.getValue("stressScore"), 0.0)
        assertEquals(live.debt!!.owed.toDouble(), back.getValue("debt"), 0.0)
        assertEquals(live.hrvStatus!!.avg7, back.getValue("hrv7"), 0.0)
        assertEquals(live.load!!.ratio!!, back.getValue("load"), 0.0)
        assertEquals(live.strain!!.today.toDouble(), back.getValue("strain"), 0.0)
        // no look-ahead: a wild day after it, and other minutes after it, change nothing
        val wild = Sample34.days.map { if (it.date == Sample34.today) it.copy(rest = 95.0, hrv = 9.0, steps = 60_000) else it }
        val wildMin = { day: LocalDate -> if (day.isAfter(d)) Minutes.made(day, IntArray(1440) { 180 }, IntArray(1440) { 200 }) else Sample34.minutes(day) }
        assertEquals(back, ScoreHistory.pass(wild, wildMin, listOf(d), Sample34.zone, Sample34.zones, 480).getValue(d))
    }

    @Test fun scoreHistoryIsKeptPerAlgorithmVersion() {
        val h = ScoreHistory(tmp.root)
        val d = LocalDate.of(2026, 1, 2)
        h.put(mapOf(d to mapOf("readiness" to 71.0, "load" to 1.0625)))
        h.save()
        File(tmp.root, "scores-v0.csv").writeText("2026-01-01,readiness=50.0000\n")
        val again = ScoreHistory(tmp.root)
        assertTrue(again.load())
        assertEquals(mapOf(d to mapOf("readiness" to 71.0, "load" to 1.0625)), again.all())
        // an older algorithm's file is dropped, never shown
        assertFalse(File(tmp.root, "scores-v0.csv").exists())
    }

    @Test fun minuteFilesFrom31To33ReadUnderThe34Reader() {
        val d = LocalDate.of(2026, 3, 4)
        val hr = IntArray(1440) { if (it in 300..400) 60 + it % 7 else 0 }
        val st = IntArray(1440) { if (it in 500..520) 100 else 0 }
        val v1 = File(tmp.root, "v1.bin")
        DataOutputStream(v1.outputStream().buffered()).use { o ->
            o.writeInt(1); o.writeInt(1440)
            for (x in hr) o.writeByte(x)
            for (x in st) o.writeShort(x)
        }
        val m1 = Minutes.read(v1, d)!!
        assertArrayEquals(hr, m1.hr)
        assertArrayEquals(st, m1.steps)
        assertNull(m1.lo)
        // written again by 3.4 (format 2, compressed) with each minute's low and high
        val lo = IntArray(1440) { if (hr[it] > 0) hr[it] - 3 else 0 }
        val hi = IntArray(1440) { if (hr[it] > 0) hr[it] + 4 else 0 }
        val v2 = File(tmp.root, "v2.bin")
        Minutes(d, hr, st, lo, hi).write(v2)
        val m2 = Minutes.read(v2, d)!!
        assertArrayEquals(hr, m2.hr)
        assertArrayEquals(st, m2.steps)
        assertArrayEquals(lo, m2.lo)
        assertArrayEquals(hi, m2.hi)
        assertTrue("compressed: ${v2.length()} vs ${v1.length()}", v2.length() < v1.length())
        // a v1 day written again without its lows and highs keeps the mean as both
        Minutes(d, hr, st).write(v2)
        assertArrayEquals(hr, Minutes.read(v2, d)!!.lo)
    }

    @Test fun storageDeletesBeforeADayAndKeepsTheRest() {
        val a = Archive(tmp.root)
        val days = (0L until 10L).map { LocalDate.of(2024, 1, 1).plusDays(it * 100) }
        for (d in days) {
            a.put(DayRec(d, steps = 1000), fill = true)
            a.putMinutes(Minutes.made(d, IntArray(1440) { 60 }, IntArray(1440)))
        }
        a.save()
        assertEquals(days, a.minuteDays())
        val cut = days[4]
        a.deleteBefore(cut)
        assertEquals(days.drop(4), a.minuteDays())
        assertEquals(days.drop(4), a.days().map { it.date })
        assertTrue(a.bytes() > 0)
        a.deleteAll()
        assertTrue(a.minuteDays().isEmpty())
        assertTrue(a.days().isEmpty())
    }

    @Test fun frameMeterPercentilesAndLateShare() {
        val m = FrameMeter(File(tmp.root, "frames.txt"))
        m.frame("LIVE", 5f, false) // off: not counted
        m.on = true
        for (k in 1..100) m.frame("LIVE", k.toFloat(), k > 16)
        m.frame("DATA", 8f, false)
        m.recompositions("LIVE", 3, 1_000_000_000L)
        val live = m.pages().first { it.page == "LIVE" }
        assertEquals(100, live.frames)
        assertEquals(84f, live.slowPct, 0.01f)
        assertEquals(50.25f, live.p50, 0.01f)
        assertEquals(95.25f, live.p95, 0.01f)
        assertEquals(99.25f, live.p99, 0.01f)
        assertEquals(3f, live.recomp!!, 0.001f)
        assertTrue(m.report().contains("LIVE: 100, 84.0 %"))
        m.save()
        val again = FrameMeter(File(tmp.root, "frames.txt"))
        again.load()
        assertEquals(m.pages().map { it.copy(recomp = null) }, again.pages())
        assertTrue(again.on)
    }

    @Test fun seriesKeepGapsAndUsualIsTheMiddleHalfOfTheMonthBefore() {
        val rest = Sample34.series("rest")
        assertNull(rest.at(Sample34.today.minusDays(615)))
        assertNotNull(rest.at(Sample34.today.minusDays(630)))
        val i = rest.size - 1
        val u = rest.usual(i)!!
        val month = (1..30).map { rest.values[i - it] }.filter { !it.isNaN() }.sorted()
        assertEquals(Stats.pctl(month, 0.25), u.first, 1e-9)
        assertEquals(Stats.pctl(month, 0.75), u.second, 1e-9)
        assertTrue(u.second >= u.first)
        // the best resting heart is the lowest
        assertEquals(rest.values.filter { !it.isNaN() }.min(), rest.best()!!.second, 0.0)
    }
}
