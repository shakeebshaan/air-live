package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** 5.1 A: still fixes into the day's stays, the one-time switch-on and what stops the trail (made-up spots in open sea). */
class TrailStayTest {
    private val z = ZoneOffset.UTC
    private val day = LocalDate.of(2030, 3, 13)
    private val s0 = day.atStartOfDay(z).toInstant().toEpochMilli()
    private val s1 = day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int = 0) = s0 + (h * 60 + m) * 60_000L
    private val home = 0.5 to 0.5
    private val cafe = 0.5 to 0.52 // about 2.2 km east
    private val m = 111_320.0

    /** A still fix every [step] minutes from [h0]:[m0] to [h1]:[m1] near [p] (a few metres of wobble, [acc] m). */
    private fun still(p: Pair<Double, Double>, h0: Int, m0: Int, h1: Int, m1: Int, step: Int = 15, acc: Float = 40f): List<Pt> {
        val out = ArrayList<Pt>()
        var t = at(h0, m0)
        var k = 0
        while (t <= at(h1, m1)) { out += Pt(t, p.first + (k % 3 - 1) * 20 / m, p.second, acc); t += step * 60_000L; k++ }
        return out
    }

    private fun line(t0: Long, secs: Int, a: Pair<Double, Double>, b: Pair<Double, Double>, step: Int = 5) =
        (0..secs step step).map { s -> val f = s.toDouble() / secs; Pt(t0 + s * 1000L, a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f, 8f, null, null, 90) }

    @Test fun aStillDayHasAPlaceEveryHour() {
        val fixes = still(home, 0, 0, 23, 45)
        val d = TrailMath.day(day, emptyList(), emptyList(), null, z, fixes)
        assertTrue("no legs on a still day", d.legs.isEmpty())
        val st = PlaceMath.stays(d, z, s1)
        assertEquals(1, st.size)
        assertEquals(at(0, 0), st[0].from)
        assertEquals(s1, st[0].to)
        assertEquals((0 until 24).toSet(), StayMath.hours(st, day, z))
        assertTrue(TrackMath.dist(st[0].lat, st[0].lon, home.first, home.second) < 30)
    }

    @Test fun aMoveWithoutGpsGivesTwoPlaces() {
        val fixes = still(home, 0, 0, 9, 0) + still(cafe, 9, 40, 13, 0) + still(home, 13, 30, 23, 45)
        val st = StayMath.merge(emptyList(), emptyList(), fixes, s0, s1)
        assertEquals(3, st.size)
        assertEquals(at(9, 15), st[0].to) // the last fix at 9:00 stands 15 minutes
        assertEquals(at(9, 40), st[1].from)
        assertTrue(TrackMath.dist(st[1].lat, st[1].lon, cafe.first, cafe.second) < 30)
        // 9:15-9:40 and 13:15-13:30 stay gaps: nothing is guessed between two places
        assertFalse(st.any { it.from < at(9, 40) && it.to > at(9, 15) })
    }

    @Test fun eachFixStandsForAtMost15MinutesAndUpTo() {
        val st = StayMath.groups(listOf(Pt(at(10, 0), home.first, home.second, 30f)), s0, s1)
        assertEquals(at(10, 15), st.single().to)
        // up to now: a fix at 10:00 seen at 10:05 stands only to 10:05
        assertEquals(at(10, 5), StayMath.groups(listOf(Pt(at(10, 0), home.first, home.second, 30f)), s0, at(10, 5)).single().to)
        // fixes deferred by Doze at the same place still join: 01:00 and 05:00, nothing between
        val night = StayMath.groups(listOf(Pt(at(1, 0), home.first, home.second, 30f), Pt(at(5, 0), home.first, home.second, 30f)), s0, s1)
        assertEquals(1, night.size)
        assertEquals(at(1, 0) to at(5, 15), night[0].from to night[0].to)
    }

    @Test fun poorFixesAreLeftOut() {
        val fixes = listOf(Pt(at(8, 0), home.first, home.second, 40f), Pt(at(8, 15), cafe.first, cafe.second, 900f), Pt(at(8, 30), home.first, home.second, 60f))
        val st = StayMath.groups(fixes, s0, s1)
        assertEquals(1, st.size)
        assertEquals(at(8, 0) to at(8, 45), st[0].from to st[0].to)
        assertTrue(StayMath.groups(listOf(Pt(at(8, 0), home.first, home.second, 251f)), s0, s1).isEmpty())
    }

    /** A day out: at home, a walk to the cafe 9:00-9:30 (GPS), there, back 16:00-16:30, home again. */
    private fun dayOut(stayPts: List<Pt>): DayTrail {
        val pts = line(at(9, 0), 1800, home, cafe) + line(at(16, 0), 1800, cafe, home)
        val marks = listOf(DoingMark(at(9, 0), Doing.WALK, 'g'), DoingMark(at(9, 30), Doing.STILL, 'g'), DoingMark(at(16, 0), Doing.WALK, 'g'), DoingMark(at(16, 30), Doing.STILL, 'g'))
        return TrailMath.day(day, pts, marks, null, z, stayPts)
    }

    @Test fun stillFixesThatAgreeChangeNothing() {
        val base = dayOut(emptyList())
        val legOnly = PlaceMath.stays(base, z, s1)
        val agree = still(home, 0, 0, 8, 45) + still(cafe, 9, 45, 15, 45) + still(home, 16, 45, 23, 45)
        val withFixes = dayOut(agree)
        assertEquals(legOnly, PlaceMath.stays(withFixes, z, s1))
        // the still fixes never join the moving line
        assertEquals(base.pts, withFixes.pts)
        assertEquals(base.legs, withFixes.legs)
        assertEquals(agree.size, withFixes.stayPts.size)
    }

    @Test fun aStillGroupFarAwayWinsItsOwnSpan() {
        // before the walk the phone was somewhere else 2 km off (carried there and back without GPS, 1:00-3:00)
        val away = still(0.5 to 0.48, 1, 0, 2, 45)
        val st = PlaceMath.stays(dayOut(away), z, s1)
        val first = st.first()
        assertEquals(at(0, 0) to at(1, 0), first.from to first.to) // the leg stay before, cut at 1:00
        val mid = st[1]
        assertEquals(at(1, 0) to at(3, 0), mid.from to mid.to)
        assertTrue(TrackMath.dist(mid.lat, mid.lon, 0.5, 0.48) < 30)
        assertEquals(at(3, 0) to at(9, 0), st[2].from to st[2].to) // and the rest of the leg stay after it
        assertTrue(st.zipWithNext().all { (a, b) -> a.to <= b.from })
    }

    @Test fun stillFixesDuringALegAreLeftOut() {
        // a late delivery while walking (9:10) must not make a stay in the middle of the walk
        val late = listOf(Pt(at(9, 10), 0.5, 0.51, 50f))
        val st = PlaceMath.stays(dayOut(late), z, s1)
        assertEquals(PlaceMath.stays(dayOut(emptyList()), z, s1), st)
    }

    @Test fun switchedOnOnceNeverTwice() {
        // an install from before 5.1 with the trail off: on, flag set
        val (w, f) = TrailCfg.migrate51(TrailCfg(on = false, autoWorkouts = false).line(), false)
        assertTrue(w!!.on)
        assertFalse("the user's other choices stay", w.autoWorkouts)
        assertTrue(f)
        // switched off again after 5.1: the flag stops a second flip
        assertEquals(null to true, TrailCfg.migrate51(TrailCfg(on = false).line(), true))
        // already on, or a fresh install: nothing to write, the flag is set
        assertEquals(null to true, TrailCfg.migrate51(TrailCfg(on = true).line(), false))
        assertEquals(null to true, TrailCfg.migrate51(null, false))
        assertTrue("a fresh install is on", TrailCfg.parse(null).on)
        assertTrue(TrailCfg().on)
        // an old stored line still reads as it was
        assertFalse(TrailCfg.parse("0,0,1").on)
    }

    @Test fun whatStopsTheTrail() {
        val ok = BlockSnap(on = true, always = true, locationOn = true, saver = false, restricted = false)
        assertTrue(TrailBlocks.of(ok).isEmpty())
        assertEquals(listOf(TrailBlock.ALWAYS, TrailBlock.LOCATION_OFF, TrailBlock.SAVER, TrailBlock.RESTRICTED),
            TrailBlocks.of(BlockSnap(on = true, always = false, locationOn = false, saver = true, restricted = true)))
        assertEquals(listOf(TrailBlock.SAVER), TrailBlocks.of(ok.copy(saver = true)))
        assertTrue("off says Off by its own switch, no lines", TrailBlocks.of(BlockSnap(false, false, false, true, true)).isEmpty())
        // the one action each: Setup's own step where it has one, else the system page
        assertEquals(Perm.LOCATION_ALWAYS to null, TrailBlocks.action(TrailBlock.ALWAYS))
        assertEquals(Perm.BATTERY to null, TrailBlocks.action(TrailBlock.RESTRICTED))
        assertNull(TrailBlocks.action(TrailBlock.LOCATION_OFF).first)
        assertNull(TrailBlocks.action(TrailBlock.SAVER).first)
        for (b in TrailBlock.entries) {
            val (line, word) = TrailBlocks.words(b)
            assertTrue(line.length in 20..120 && word.isNotBlank())
        }
    }
}
