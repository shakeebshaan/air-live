package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 3.1: the app's own day history (made-up values only). */
class ArchiveTest {
    private val zone = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 3, 10)
    private fun at(min: Int): Instant = day.atStartOfDay(zone).toInstant().plusSeconds(min * 60L)
    private fun row(k: Kind, a: Int, b: Int, v: Double) = HcRow(k, "band", at(a), at(b), v)

    @Test fun minutesAverageHeartRateAndSpreadSteps() {
        val m = Minutes.of(
            day, zone,
            listOf(HcRow(Kind.HEART_RATE, "band", at(5).plusSeconds(10), at(5).plusSeconds(10), 60.0), HcRow(Kind.HEART_RATE, "band", at(5).plusSeconds(40), at(5).plusSeconds(40), 70.0)),
            listOf(row(Kind.STEPS, 100, 110, 100.0), row(Kind.STEPS, 200, 200, 7.0)),
        )
        assertEquals(1440, m.size)
        assertEquals(65, m.hr[5])
        assertEquals(0, m.hr[6])
        assertEquals(10, m.steps[100])
        assertEquals(10, m.steps[109])
        assertEquals(0, m.steps[110])
        assertEquals(7, m.steps[200])
        assertEquals(107, m.steps.sum())
    }

    @Test fun minutesAndDaysRoundTrip() {
        val dir = Files.createTempDirectory("arch").toFile()
        try {
            val m = Minutes(day, IntArray(1440) { if (it % 7 == 0) 0 else 50 + it % 90 }, IntArray(1440) { it % 130 })
            val f = File(dir, "m.bin")
            m.write(f)
            val back = Minutes.read(f, day)!!
            assertArrayEquals(m.hr, back.hr)
            assertArrayEquals(m.steps, back.steps)
            val n = Sleep(at(-60), at(420), 440, 70, 260, 90, 20)
            val r = DayRec(day, 9100, 6800.0, 2400.0, null, 31.0, 57.5, 46.0, 14.5, -0.2, 96.1, 44.2, 70.1, n, listOf(Sleep(at(840), at(880), 35)), 1380, 99_000, 14, 6600, 6200, 71)
            assertEquals(r, DayRec.parse(r.line()))
            val empty = DayRec(day.plusDays(1))
            assertEquals(empty, DayRec.parse(empty.line()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun archiveMergesSavesKeepsAndDeletesBefore() {
        val dir = Files.createTempDirectory("arch").toFile()
        try {
            val a = Archive(dir)
            a.load()
            a.put(DayRec(day, steps = 1000, rest = 60.0))
            a.put(DayRec(day, steps = 2000)) // newer read wins, keeps what it lacks
            assertEquals(2000, a.day(day)!!.steps)
            assertEquals(60.0, a.day(day)!!.rest!!, 0.0)
            a.put(DayRec(day, steps = 5, hrv = 40.0), fill = true) // an older read only fills gaps
            assertEquals(2000, a.day(day)!!.steps)
            assertEquals(40.0, a.day(day)!!.hrv!!, 0.0)
            // 3.4: minutes are kept forever; only "delete before" drops them
            val old = day.minusDays(400)
            a.putMinutes(Minutes.empty(old, zone))
            a.putMinutes(Minutes.empty(day, zone))
            a.save()
            assertTrue(File(dir, "min/$old.bin").exists())
            assertTrue(File(dir, "min/$day.bin").exists())
            val b = Archive(dir)
            b.load()
            assertEquals(a.days(), b.days())
            assertEquals(day, b.first())
            assertTrue(b.hasMinutes(day))
            assertNotNull(b.minutes(day))
            assertEquals(listOf(old, day), b.minuteDays())
            b.deleteBefore(day)
            assertFalse(File(dir, "min/$old.bin").exists())
            assertTrue(File(dir, "min/$day.bin").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun beatsFillShortGapsOnly() {
        val hr = IntArray(100)
        hr[0] = 60; hr[11] = 60 // 10 minutes missing: filled
        hr[50] = 80; hr[90] = 80 // 39 missing: not filled
        assertEquals(60 + 60 + 600 + 80 + 80, DayMath.beats(hr).toInt())
        assertEquals(60L, DayMath.beats(hr, 1))
    }

    @Test fun stressNeedsStillnessAwakeAndHighHeart() {
        val hr = IntArray(1440) { 65 }
        val st = IntArray(1440)
        for (i in 600 until 610) hr[i] = 90 // still, 30 over resting 60
        for (i in 700 until 710) { hr[i] = 90; st[i] = 40 } // moving: not stress
        for (i in 60 until 70) hr[i] = 90 // asleep: not stress
        val m = Minutes(day, hr, st)
        val asleep = BooleanArray(1440) { it < 400 }
        val mask = DayMath.stressMask(m, 60.0, asleep)
        assertEquals(10, mask.count { it })
        assertTrue(mask[600] && !mask[705] && !mask[65])
        // steps 2 minutes away also break stillness
        st[611] = 5
        assertFalse(DayMath.stressMask(Minutes(day, hr, st), 60.0, asleep)[609])
    }

    @Test fun walkingNeedsFiveSteadyMinutes() {
        val hr = IntArray(1440) { 90 }
        val st = IntArray(1440)
        for (i in 100 until 105) st[i] = 110
        for (i in 200 until 204) st[i] = 110
        for (i in 300 until 306) st[i] = 150 // running pace: not an easy walk
        val w = DayMath.walkMask(Minutes(day, hr, st))
        assertEquals(5, w.count { it })
        val d = DayMath.derive(Minutes(day, hr, st), 60.0, emptyList(), zone)
        assertEquals(550, d.walkSteps)
        assertEquals(450, d.walkBeats)
        assertEquals(1440, d.wear)
    }

    @Test fun nightIsTheLongestEndingThatDayAndNapsAreDaytime() {
        val n1 = Sleep(at(-70), at(400), 440)
        val n2 = Sleep(at(-330), at(-150), 170) // an earlier sleep over an hour before n1 (6.0 C-63: closer ones join): not the night
        val nap = Sleep(at(13 * 60), at(13 * 60 + 40), 33)
        val evening = Sleep(at(21 * 60), at(21 * 60 + 30), 25) // after 20:00: not a nap
        val (n, naps) = DayMath.nightAndNaps(day, zone, listOf(n1, n2, nap, evening))
        assertEquals(n1, n)
        assertEquals(listOf(nap), naps)
        assertNull(DayMath.nightAndNaps(day.plusDays(1), zone, listOf(n1)).first)
    }

    @Test fun dayLinesFromHealthConnectAndMinutes() {
        val trends = mapOf(Kind.STEPS to listOf(DayPoint(day, 8000.0)), Kind.RESTING_HR to listOf(DayPoint(day, 58.0)), Kind.HRV to listOf(DayPoint(day.minusDays(1), 41.0)))
        val m = Minutes(day, IntArray(1440) { 70 }, IntArray(1440))
        val out = DayBuild.days(trends, listOf(Sleep(at(-60), at(420), 450)), { if (it == day) m else null }, day.minusDays(2), day, zone)
        assertEquals(2, out.size) // the day before has HRV only; two days before has nothing and is left out
        val d = out.last()
        assertEquals(8000, d.steps)
        assertEquals(450, d.night!!.asleep)
        assertEquals(1440, d.wear)
        assertEquals(70, d.hrAvg)
        assertEquals(0, d.stress) // 70 is not 20 over 58
        assertEquals(41.0, out.first().hrv!!, 0.0)
    }
}
