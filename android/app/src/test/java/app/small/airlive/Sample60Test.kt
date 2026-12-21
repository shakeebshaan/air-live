package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 6.0 row 8 (P-44): the made-up day every shot draws agrees with itself, number by number, before any render is made.
 */
class Sample60Test {
    private val s = RedSample.full
    private val zone = Sample34.zone
    private val today = Sample34.today
    private val nowMs = Sample.now.toEpochMilli()

    @Test fun todaysKmAndKcalMatchItsSteps() {
        val h = s.history!!
        val steps = StepsNow.steps(s, today, zone)!!
        val stride = h.distanceM!! / steps
        assertTrue("stride $stride", stride in 0.70..0.80)
        val rec = s.insight!!.year.last { it.date == today }
        assertEquals(rec.distM!!, h.distanceM!!, 1.0)
        assertEquals(rec.kcal!!, h.totalKcal!!, 1.0)
        assertTrue(h.activeKcal!! < h.totalKcal!!)
    }

    @Test fun theWeekAveragesItsOwnDays() {
        val year = s.insight!!.year
        val w = RlWeek.of(year, today, StepsNow.steps(s, today, zone)?.toInt(), s.phoneDays, open = true)
        val vals = w.days.mapNotNull { it.second }
        assertEquals(Math.round(vals.average()).toInt(), w.average)
        for ((d, v) in w.days) {
            val r = year.first { it.date == d }
            assertTrue("stride on $d", r.distM!! / v!! in 0.70..0.80)
        }
    }

    @Test fun theLiveHeartIsTheSittingHeart() {
        val bpm = s.bpm!!
        val z = s.zones!!
        val still = s.burn.stillNow!!
        assertEquals(Sample60.STILL_MIN, still.stillMin)
        // still for 32 minutes: the heart is under zone 1, and the graph's newest minutes agree with the live beat
        assertTrue("bpm $bpm", bpm < z.bounds[0])
        val last = s.heartToday!!.perMinute().filterNotNull().takeLast(5)
        assertTrue("last minutes $last vs $bpm", last.all { abs(it - bpm) <= 6 })
        assertTrue(SampleHeart.live3.filter { it > 0 }.all { abs(it - bpm) <= 6 })
        assertEquals(null, s.spm)
        // no walk after the sit began
        val from = nowMs - Sample60.STILL_MIN * 60_000L
        assertTrue(s.marks.none { it.t >= from && it.what != Doing.STILL })
    }

    @Test fun theRunAgreesWithItsRoute() {
        val run = s.history!!.workouts.first { it.start.atZone(zone).toLocalDate() == today }
        val route = s.trackStats!!
        assertEquals(Sample60.RUN_HIGH, run.maxHr)
        assertEquals(route.maxBpm, run.maxHr)
        assertEquals(route.distanceM, run.distanceM!!, 100.0)
        val h = s.heartToday!!
        val a = ((run.start.toEpochMilli() - h.startMs) / 60_000L).toInt()
        val b = ((run.end.toEpochMilli() - h.startMs) / 60_000L).toInt()
        val top = (a until b).maxOf { h.bpm[it] }
        assertTrue("minute top $top", top <= run.maxHr!!)
        assertTrue((a until b).maxOf { h.hi[it] } <= run.maxHr!!)
    }

    @Test fun nothingIsNewerThanTheClock() {
        val h = s.history!!
        assertTrue(!h.readAt.isAfter(Sample.now))
        assertTrue(h.newest?.isAfter(Sample.now) != true)
        val hd = s.heartToday!!
        assertTrue(hd.startMs + hd.upTo * 60_000L <= nowMs + 60_000L)
        assertTrue(s.history!!.workouts.all { !it.end.isAfter(Sample.now) })
    }
}
