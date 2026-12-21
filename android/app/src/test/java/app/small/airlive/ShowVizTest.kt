package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 4.2 fork B: the logic behind the body figure, sleep field, ridges, skyline, year rings and body weather (ShowViz.kt). Made-up numbers. */
class ShowVizTest {
    private val day = LocalDate.of(2026, 12, 6)

    // ---------------------------------------------------------------- G3 body figure

    @Test fun hologramMissingPartsSayWhatFillsThem() {
        val p = Hologram.parts(HoloIn())
        assertEquals(5, p.size)
        assertTrue(p.all { it.level == null && it.value == null })
        assertEquals("No night synced yet", p.first { it.id == HoloId.HEAD }.word)
        assertEquals("No steps synced today", p.first { it.id == HoloId.LEGS }.word)
        assertTrue(p.none { it.watch })
    }

    @Test fun hologramSleepAndStepsAgainstNeedAndGoal() {
        val p = Hologram.parts(HoloIn(sleepMin = 240, need = 480, steps = 20_000L, goal = 10_000)).associateBy { it.id }
        assertEquals(0.6f, p[HoloId.HEAD]!!.level!!, 1e-4f)
        assertEquals(1.0f, p[HoloId.LEGS]!!.level!!, 1e-4f) // capped at the goal
        assertEquals("night", p[HoloId.HEAD]!!.route)
        assertEquals("steps", p[HoloId.LEGS]!!.route)
    }

    @Test fun eachPartGlowsWithItsReading() { // 5.2 G-b, G3 "each part lights with its reading"
        assertEquals(0f, Hologram.glow(null), 0f) // no reading: no glow
        val steps = listOf(0.2f, 0.5f, 0.7f, 0.95f).map { Hologram.glow(it) }
        for (i in 1 until steps.size) assertTrue("stronger reading, stronger glow", steps[i] > steps[i - 1])
        assertEquals(1f, Hologram.glow(1f), 0f)
        assertEquals(Hologram.glow(0.61f), Hologram.glow(0.79f), 0f) // in the tint's own four steps
        val p = Hologram.parts(HoloIn(sleepMin = 240, need = 480, steps = 20_000L, goal = 10_000)).associateBy { it.id }
        assertTrue(Hologram.glow(p[HoloId.LEGS]!!.level) > Hologram.glow(p[HoloId.HEAD]!!.level)) // goal met > half the sleep
        assertEquals(0f, Hologram.glow(p[HoloId.LUNGS]!!.level), 0f)
        // the halo stays soft: full glow adds up to well under the part's own strongest tint near its edge
        val near = 1f - Math.pow(1.0 - Hologram.GLOW_ALPHA, Hologram.GLOW_RINGS.toDouble()).toFloat()
        assertTrue(near in 0.25f..0.45f)
        // the live heart's glow swells on a beat and settles between beats
        assertEquals(0.6f, Hologram.heartGlow(1f), 1e-6f)
        assertEquals(1f, Hologram.heartGlow(1.15f), 1e-6f)
        assertTrue(Hologram.heartGlow(1.07f) in 0.6f..1f)
    }

    // ---------------------------------------------------------------- G10 fly over (5.2 G-c)

    @Test fun theFlightRunsForwardInTimeAndLandsWithTodayAhead() {
        val n = 30
        assertEquals(FlyOver.START, FlyOver.camAt(0f, n), 0f)
        assertEquals(FlyOver.end(n), FlyOver.camAt(FlyOver.SECONDS, n), 1e-5f)
        assertEquals(FlyOver.end(n), FlyOver.camAt(FlyOver.SECONDS * 3, n), 1e-5f) // then holds
        assertEquals(n - 1 - FlyOver.AHEAD, FlyOver.end(n), 0f)
        var last = -99f
        for (k in 0..140) { val c = FlyOver.camAt(k / 10f, n); assertTrue("forward only", c >= last); last = c }
        // eases in and out: the first and last half second move less than half a second in the middle
        val mid = FlyOver.camAt(7.25f, n) - FlyOver.camAt(6.75f, n)
        assertTrue(FlyOver.camAt(0.5f, n) - FlyOver.camAt(0f, n) < mid / 3)
        assertTrue(FlyOver.camAt(14f, n) - FlyOver.camAt(13.5f, n) < mid / 3)
        // the day it looks at: the oldest at the start, today at the end
        assertEquals(0, FlyOver.dayAhead(FlyOver.START, n))
        assertEquals(n - 1, FlyOver.dayAhead(FlyOver.end(n), n))
        assertEquals(FlyOver.START, FlyOver.end(0), 0f) // no days: no flight backwards
        assertEquals(FlyOver.end(n), FlyOver.clamp(99f, n), 0f)
        assertEquals(FlyOver.START, FlyOver.clamp(-99f, n), 0f)
    }

    @Test fun thePerspectiveIsAFlightAboveTheRidges() {
        val w = 1000f; val h = 1200f; val o = FloatArray(2); val q = FloatArray(2)
        assertTrue(FlyOver.CAM_Y > FlyOver.RIDGE_H) // the camera is above every ridge
        assertFalse(FlyOver.project(0f, 0f, 5f, 5f, w, h, o)) // at the camera: not drawn
        assertFalse(FlyOver.project(0f, 0f, 4f, 5f, w, h, o)) // behind it
        // a farther ridge's base sits higher on the screen and narrower, all of it below the horizon
        assertTrue(FlyOver.project(-FlyOver.HALF_W, 0f, 8f, 5f, w, h, o) && FlyOver.project(-FlyOver.HALF_W, 0f, 12f, 5f, w, h, q))
        assertTrue(q[1] < o[1] && q[0] > o[0])
        for (day in 6..40) for (y in listOf(0f, FlyOver.RIDGE_H)) {
            assertTrue(FlyOver.project(0f, y, day.toFloat(), 5f, w, h, o))
            assertTrue("below the horizon", o[1] > h * FlyOver.HORIZON)
            assertEquals(w / 2, o[0], 1e-3f) // midday runs straight to the vanishing point
        }
        // a ridge's peak stands above its own base
        FlyOver.project(0f, 0f, 9f, 5f, w, h, o); FlyOver.project(0f, FlyOver.RIDGE_H, 9f, 5f, w, h, q)
        assertTrue(q[1] < o[1])
        assertEquals(-FlyOver.HALF_W, FlyOver.x(0), 1e-6f)
        assertEquals(FlyOver.HALF_W, FlyOver.x(Landscape.BINS - 1), 1e-6f)
        assertEquals(0f, FlyOver.y(40f, 50, 120), 0f)
        assertEquals(FlyOver.RIDGE_H, FlyOver.y(200f, 50, 120), 0f)
    }

    @Test fun ridgesFadeInPastTheCameraAndIntoTheHaze() {
        assertEquals(0f, FlyOver.fade(5f, 5f), 0f)
        assertEquals(0f, FlyOver.fade(5.5f, 5f), 0f) // 0.1 ahead: inside the near plane
        assertTrue(FlyOver.fade(9f, 5f) > 0.95f) // a few days ahead: full strength
        assertTrue(FlyOver.fade(30f, 5f) < FlyOver.fade(12f, 5f)) // haze
        // at the start of the flight today, 32 days off, still shows
        assertTrue(FlyOver.fade(29f, FlyOver.START) >= 0.3f - 1e-4f)
        for (k in 0..300) assertTrue(FlyOver.fade(5f + k / 10f, 5f) in 0f..1f)
    }

    @Test fun hologramLiveHeartTakesItsZone() {
        val h = Hologram.parts(HoloIn(liveBpm = 150, liveZone = 4, rest = 60)).first { it.id == HoloId.HEART }
        assertEquals("Zone 4", h.word)
        assertEquals("live", h.route)
        assertEquals(0.35f + 0.13f * 4, h.level!!, 1e-4f)
        val below = Hologram.parts(HoloIn(liveBpm = 80, liveZone = 0)).first { it.id == HoloId.HEART }
        assertEquals("Below zone 1", below.word)
    }

    @Test fun hologramRestingAboveUsualIsWatch() {
        val usual = Norm(60.0, 57.0, 63.0, 30)
        val high = Hologram.parts(HoloIn(rest = 70, restUsual = usual)).first { it.id == HoloId.HEART }
        assertTrue(high.watch)
        assertEquals("number:rest", high.route)
        val inside = Hologram.parts(HoloIn(rest = 61, restUsual = usual)).first { it.id == HoloId.HEART }
        assertFalse(inside.watch)
        assertTrue(high.level!! > inside.level!!)
        // without a usual: middle tint, never a watch
        val noUsual = Hologram.parts(HoloIn(rest = 70)).first { it.id == HoloId.HEART }
        assertEquals(0.6f, noUsual.level!!, 1e-4f)
        assertFalse(noUsual.watch)
    }

    @Test fun hologramSkinAndBreathing() {
        val p = Hologram.parts(HoloIn(skinDelta = 0.6, breath = 18.0, breathUsual = Norm(14.0, 13.5, 14.5, 30))).associateBy { it.id }
        assertTrue(p[HoloId.SKIN]!!.watch)
        assertEquals(0.84f, p[HoloId.SKIN]!!.level!!, 1e-4f)
        assertTrue(p[HoloId.LUNGS]!!.watch)
        assertFalse(Hologram.parts(HoloIn(skinDelta = 0.2)).first { it.id == HoloId.SKIN }.watch)
    }

    @Test fun hologramStepsAreFourFlatSteps() {
        assertEquals(0, Hologram.step(0.2f))
        assertEquals(1, Hologram.step(0.4f))
        assertEquals(2, Hologram.step(0.79f))
        assertEquals(3, Hologram.step(1f))
        assertEquals(0.3f, Hologram.vsUsual(0.0, Norm(60.0, 57.0, 63.0, 30)), 1e-4f) // floor
    }

    // ---------------------------------------------------------------- G9 sleep field

    private fun night(d: LocalDate, asleep: Int = 450, deep: Int? = 72, light: Int? = 260, rem: Int? = 100, awake: Int? = 30) = NightIn(d, asleep, deep, light, rem, awake)

    @Test fun skyCountsOneDotPerMinutesOfEachStage() {
        assertEquals(listOf(12, 17, 10, 0), NightSky.counts(night(day)).toList())
        // capped
        assertEquals(listOf(16, 18, 14, 0), NightSky.counts(night(day, deep = 300, light = 600, rem = 300)).toList())
        // a night without stages: grey dots by minutes asleep
        assertEquals(listOf(0, 0, 0, 24), NightSky.counts(night(day, asleep = 500, deep = null)).toList())
        assertEquals(listOf(0, 0, 0, 8), NightSky.counts(night(day, asleep = 120, deep = null)).toList())
    }

    @Test fun skySameNightSameDots() {
        val a = NightSky.stars(night(day))
        assertEquals(a, NightSky.stars(night(day)))
        assertTrue(a != NightSky.stars(night(day.minusDays(1))))
        assertEquals(12, a.count { it.stage == 3 })
        // deep dots sit nearer the middle than REM may reach
        assertTrue(a.filter { it.stage == 3 }.all { kotlin.math.hypot(it.x, it.y) <= 0.6f + 1e-4f })
        assertTrue(a.all { kotlin.math.hypot(it.x, it.y) <= 1f + 1e-4f })
    }

    @Test fun skyLinksChainTheDeepDots() {
        val st = NightSky.stars(night(day))
        val links = NightSky.links(st)
        assertEquals(11, links.size) // a chain through all 12 deep dots
        assertTrue(links.all { (p, q) -> st[p].stage == 3 && st[q].stage == 3 })
        assertTrue(NightSky.links(emptyList()).isEmpty())
    }

    @Test fun skyFieldNewestInTheMiddleAtMost30() {
        val nights = (0 until 40).map { night(day.minusDays(it.toLong())) }.shuffled(java.util.Random(4))
        val g = NightSky.galaxy(nights)
        assertEquals(30, g.size)
        assertEquals(day, g[0].night.date)
        assertEquals(0f, g[0].cx, 1e-6f)
        assertEquals(0.34f, g[0].size, 1e-6f)
        assertTrue(g.drop(1).all { it.size < g[0].size })
        assertEquals(day.minusDays(29), g.last().night.date)
    }

    @Test fun skyDrawInEndsBy600ms() {
        assertEquals(0f, NightSky.appearAt(0, 30), 1e-6f)
        assertTrue(NightSky.appearAt(29, 30) + NightSky.APPEAR <= 0.6f + 1e-6f)
        assertEquals(0f, NightSky.appearAt(0, 1), 1e-6f)
    }

    // ---------------------------------------------------------------- G10 ridges

    @Test fun ridgeFromMinutesIsHalfHourMeans() {
        val bpm = IntArray(1440) { m -> if (m < 30) 60 else if (m in 30 until 60) 90 else 0 }
        val r = Landscape.ridge(day, bpm, null)
        assertEquals(RidgeKind.MINUTES, r.kind)
        assertEquals(60f, r.pts[0], 1e-4f)
        assertEquals(90f, r.pts[1], 1e-4f)
        assertTrue(r.pts[2].isNaN())
        assertEquals(60, r.lo); assertEquals(90, r.hi); assertEquals(75, r.avg)
    }

    @Test fun ridgeHalfHourNeedsFiveReadings() {
        val bpm = IntArray(1440).also { for (m in 0 until 4) it[m] = 70 }
        val r = Landscape.ridge(day, bpm, 64)
        assertEquals(RidgeKind.SUMMARY, r.kind) // 4 readings are not enough: falls back to the day's average
        assertEquals(64, r.avg)
        bpm[4] = 70
        assertEquals(RidgeKind.MINUTES, Landscape.ridge(day, bpm, 64).kind)
    }

    @Test fun ridgeNothingKept() {
        val r = Landscape.ridge(day, null, null)
        assertEquals(RidgeKind.NONE, r.kind)
        assertNull(r.avg)
        assertTrue(r.pts.all { it.isNaN() })
        // a day of another length (a clock change): still split into 48
        assertEquals(RidgeKind.MINUTES, Landscape.ridge(day, IntArray(600) { 70 }, null).kind)
    }

    @Test fun ridgeSpanRoundTensAtLeast20() {
        val a = Landscape.ridge(day, IntArray(1440) { 63 }, null)
        val b = Landscape.ridge(day.minusDays(1), null, 71)
        assertEquals(60 to 80, Landscape.span(listOf(a, b)))
        assertEquals(50 to 120, Landscape.span(listOf(Landscape.ridge(day, null, null))))
        val c = Landscape.ridge(day, IntArray(1440) { if (it < 720) 48 else 131 }, null)
        assertEquals(40 to 140, Landscape.span(listOf(c)))
    }

    @Test fun ridgeDragStopsAtTheSixthOldestDay() {
        assertEquals(0f, Landscape.clampShift(-3f, 30), 1e-6f)
        assertEquals(24f, Landscape.clampShift(99f, 30), 1e-6f)
        assertEquals(10.5f, Landscape.clampShift(10.5f, 30), 1e-6f)
        assertEquals(0f, Landscape.clampShift(4f, 3), 1e-6f)
    }

    // ---------------------------------------------------------------- G11 skyline

    @Test fun skylineHourTowersFromTenMinuteBins() {
        val bins = List(144) { if (it / 6 == 9) 100 else 0 } // 600 steps between 09:00 and 10:00
        val t = Skyline.towers(bins, null)
        assertEquals(24, t.size)
        assertEquals(600, t[9].steps)
        assertEquals(0, t[10].steps)
        assertTrue(t.none { it.future })
    }

    @Test fun skylineHoursToComeHaveNoTower() {
        val bins = List(144) { 50 }
        val t = Skyline.towers(bins, 10 * 60 + 30)
        assertEquals(300, t[9].steps)
        assertEquals(0.5f, t[10].part, 1e-6f)
        assertFalse(t[10].future)
        assertTrue(t[11].future)
        assertEquals(0, t[11].steps)
        // fewer bins than a day (synced so far): missing bins count as 0
        assertEquals(0, Skyline.towers(List(10) { 5 }, null)[5].steps)
    }

    @Test fun skylineReplayRunsFourSecondsThenHolds() {
        assertEquals(0, Skyline.grownTo(0f, 600))
        assertEquals(300, Skyline.grownTo(2f, 600))
        assertEquals(600, Skyline.grownTo(4f, 600))
        assertEquals(600, Skyline.grownTo(9f, 600))
        assertEquals(0, Skyline.grownTo(-1f, 600))
    }

    // ---------------------------------------------------------------- G25 year rings

    private fun daysFrom(from: LocalDate, to: LocalDate, v: (LocalDate) -> Double?): List<Pair<LocalDate, Double>> =
        generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.mapNotNull { d -> v(d)?.let { d to it } }.toList()

    @Test fun ringsOnePerYearOldestFirst() {
        val today = LocalDate.of(2026, 12, 6)
        val days = daysFrom(LocalDate.of(2024, 3, 10), today) { 8000.0 }
        val r = TreeRings.build(days, today)
        assertEquals(listOf(2024, 2025, 2026), r.map { it.year })
        // 2024: nothing before March
        assertEquals(0f, r[0].months[0].thick, 1e-6f)
        assertNull(r[0].months[1].avg)
        assertEquals(22, r[0].months[2].days)
        // every month the same average: every band full
        assertEquals(1f, r[1].months[5].thick, 1e-6f)
        assertTrue(r.all { y -> y.scars.isEmpty() })
    }

    @Test fun ringsThicknessAgainstTheBusiestMonth() {
        val today = LocalDate.of(2026, 6, 30)
        val days = daysFrom(LocalDate.of(2026, 1, 1), today) { d -> if (d.monthValue == 2) 2000.0 else 8000.0 }
        val m = TreeRings.build(days, today).single().months
        assertEquals(0.25f + 0.75f * 0.25f, m[1].thick, 1e-4f)
        assertEquals(1f, m[0].thick, 1e-4f)
        assertEquals(0f, m[7].thick, 1e-6f) // August is still to come
        assertEquals(-1, TreeRings.step(m[7].thick))
        assertEquals(0, TreeRings.step(m[1].thick))
        assertEquals(3, TreeRings.step(m[0].thick))
    }

    @Test fun ringsMarkQuietWeeksAndWeeksWithNoData() {
        val today = LocalDate.of(2026, 3, 31)
        val quietWeek = LocalDate.of(2026, 2, 2) // a Monday
        val gapWeek = LocalDate.of(2026, 3, 2) // a Monday
        val days = daysFrom(LocalDate.of(2026, 1, 1), today) { d ->
            when {
                !d.isBefore(gapWeek) && d.isBefore(gapWeek.plusDays(7)) -> null
                !d.isBefore(quietWeek) && d.isBefore(quietWeek.plusDays(7)) -> 1500.0
                else -> 9000.0
            }
        }
        val ring = TreeRings.build(days, today).single()
        val low = ring.scars.filter { it.low }
        val none = ring.scars.filter { !it.low }
        assertEquals(listOf(quietWeek), low.map { it.weekStart })
        assertEquals(listOf(gapWeek), none.map { it.weekStart })
        assertEquals(TreeRings.angle(quietWeek.plusDays(3)), low.single().angle, 1e-4f)
    }

    @Test fun ringsEmptyAndPartialWeeks() {
        assertTrue(TreeRings.build(emptyList(), day).isEmpty())
        // a week that has not ended yet is not judged
        val today = LocalDate.of(2026, 12, 9) // a Wednesday
        val ring = TreeRings.build(daysFrom(LocalDate.of(2026, 11, 30), today) { 100.0 }, today).single()
        assertTrue(ring.scars.isEmpty())
    }

    @Test fun ringsAnglesAndMonths() {
        assertEquals(0f, TreeRings.angle(LocalDate.of(2026, 1, 1)), 1e-6f)
        assertEquals(180f, TreeRings.angle(LocalDate.of(2026, 7, 2)), 1.0f)
        assertEquals(1, TreeRings.monthAt(0f, 2026))
        assertEquals(12, TreeRings.monthAt(359.9f, 2026))
        assertEquals(7, TreeRings.monthAt(185f, 2026))
        assertEquals(1, TreeRings.monthAt(360f, 2026))
        assertEquals(12, TreeRings.monthAt(-1f, 2026))
    }

    @Test fun ringsThicknessEasesBetweenMonthMiddles() {
        val today = LocalDate.of(2026, 12, 31)
        val days = daysFrom(LocalDate.of(2026, 1, 1), today) { d -> if (d.monthValue == 1) 8000.0 else 2000.0 }
        val ring = TreeRings.build(days, today).single()
        val jan = TreeRings.thickAt(ring, TreeRings.monthMid(2026, 1))
        val feb = TreeRings.thickAt(ring, TreeRings.monthMid(2026, 2))
        val between = TreeRings.thickAt(ring, (TreeRings.monthMid(2026, 1) + TreeRings.monthMid(2026, 2)) / 2)
        assertEquals(ring.months[0].thick, jan, 1e-4f)
        assertEquals(ring.months[1].thick, feb, 1e-4f)
        assertEquals((jan + feb) / 2, between, 1e-3f)
        // across the new year: from December back into January
        val dec = TreeRings.thickAt(ring, 359f)
        assertTrue(dec > ring.months[11].thick && dec < ring.months[0].thick)
    }

    @Test fun ringsEmptyMonthIsThinNotZero() {
        val today = LocalDate.of(2026, 3, 31)
        val ring = TreeRings.build(daysFrom(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)) { 5000.0 }, today).single()
        assertEquals(0.1f, TreeRings.thickAt(ring, TreeRings.monthMid(2026, 6)), 1e-4f)
    }

    // ---------------------------------------------------------------- G26 body weather

    @Test fun weatherFromTheReadinessLabel() {
        assertEquals(BodySky.CLEAR, BodyWeather.sky("READY", false))
        assertEquals(BodySky.FAIR, BodyWeather.sky("STEADY", false))
        assertEquals(BodySky.CLOUD, BodyWeather.sky("TAKE IT EASY", false))
        assertEquals(BodySky.STORM, BodyWeather.sky("READY", true)) // off-day signs win over the score
        assertNull(BodyWeather.sky(null, true)) // no readiness yet: no weather
    }

    @Test fun weatherWordsArePlain() {
        for (s in BodySky.values()) {
            assertFalse(s.title.contains('!') || s.line.contains('!'))
            assertNotNull(s.line.takeIf { it.isNotBlank() })
            assertFalse(s.title == s.title.uppercase())
        }
    }
}
