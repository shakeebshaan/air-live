package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.12 fork L: Q4 effort ratings, S1 the 80/20 check, S2 sameness, S3 fitness / fatigue / form, S9 sweat rate, S11 the week sketch. */
class TrainingTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val z: Zones = Zones.of(35, 58)!!
    private val t0 = 1_765_000_000_000L
    private val mon: LocalDate = LocalDate.of(2026, 12, 7)
    private val wed: LocalDate = LocalDate.of(2026, 12, 9)

    private fun ms(d: LocalDate, minOfDay: Int): Long = d.atStartOfDay(zone).toInstant().toEpochMilli() + minOfDay * 60_000L

    private fun rating(i: Int, rating: Int, load: Int?): RpeRating = RpeRating("${t0 + i * 86_400_000L}", rating, load, t0 + i * 86_400_000L + 3_600_000L, t0 + i * 86_400_000L)

    /** A made-up day: a 60-minute workout at 08:00 (40 easy, 15 moderate, 5 hard), a 20-minute walk at 10:00, a 9-minute one at 11:40, 10 minutes at 150 at 12:00. */
    private fun day(d: LocalDate): Minutes {
        val hr = IntArray(1440) { 70 }
        val steps = IntArray(1440)
        for (i in 480 until 520) hr[i] = 130
        for (i in 520 until 535) hr[i] = 150
        for (i in 535 until 540) hr[i] = 165
        for (i in 600 until 620) { hr[i] = 105; steps[i] = 110 }
        for (i in 700 until 709) { hr[i] = 140; steps[i] = 120 }
        for (i in 720 until 730) hr[i] = 150
        return Minutes(d, hr, steps)
    }

    private fun span(d: LocalDate, from: Int, to: Int): Pair<Long, Long> = ms(d, from) to ms(d, to)

    // ---------------------------------------------------------------- Q4 effort rating

    @Test fun usualRatingIsTheLeastSquaresLineReadAtTheLoad() {
        // ratings on the line rating = 1 + load / 10
        val prior = (0 until 6).map { rating(it, 2 + it, 10 + it * 10) }
        val u = Rpe.usual(prior, 40)!!
        assertEquals(5.0, u.value, 1e-9)
        assertEquals(0.1, u.slope!!, 1e-9)
        assertEquals(6, u.n)
        // fewer than 6 with a load: no usual
        assertNull(Rpe.usual(prior.take(5), 40))
        assertNull(Rpe.usual(prior.take(5) + rating(9, 6, null), 40))
        // every load the same: the mean rating
        val flat = (0 until 6).map { rating(it, if (it % 2 == 0) 4 else 6, 30) }
        val f = Rpe.usual(flat, 30)!!
        assertNull(f.slope)
        assertEquals(5.0, f.value, 1e-9)
        // only the last 20 count
        val many = (0 until 25).map { rating(it, 5, 20 + it) }
        assertEquals(20, Rpe.usual(many, 30)!!.n)
        // kept between 1 and 10
        assertEquals(10.0, Rpe.usual(prior, 400)!!.value, 1e-9)
    }

    @Test fun gapRuleAndWords() {
        val prior = (0 until 6).map { rating(it, 2 + it, 10 + it * 10) }
        val hard = Rpe.gaps(prior + rating(7, 8, 40)).last()
        assertEquals(3.0, hard.gap!!, 1e-9)
        assertTrue(hard.harder)
        assertEquals("Felt like 8 for a load you usually rate 5", Rpe.words(hard))
        val near = Rpe.gaps(prior + rating(7, 6, 40)).last()
        assertFalse(near.harder)
        assertEquals("Felt like 6; you usually rate 5 at this load", Rpe.words(near))
        // the first six have no usual yet
        val first = Rpe.gaps(prior)
        assertTrue(first.all { it.usual == null })
        assertEquals("Felt like 2", Rpe.words(first.first()))
        // a skipped (tagged) rating is left out of every usual
        val skipped = Rpe.gaps(prior + rating(7, 8, 40)) { it.id == prior[0].id }.last()
        assertNull(skipped.usual)
        // the kept number: rating minus usual, one decimal
        val r = Rpe.result(hard)!!
        assertEquals(Rpe.KEY, r.key)
        assertEquals(3.0, r.value, 1e-9)
        assertEquals("rated 8; usual 5.0 at load 40; 6 sessions", r.extra)
        assertNull(Rpe.result(first.first()))
        assertEquals(1, Rpe.trend(Rpe.gaps(prior + rating(7, 8, 40))).size)
    }

    @Test fun ratingLinesAndCircuitIds() {
        val r = RpeRating("1765000000000", 7, 42, 1_765_003_600_000L, 1_765_000_000_000L)
        assertEquals(r, RpeRating.parse(r.line()))
        val c = RpeRating(Rpe.circuitId(LocalDate.of(2026, 12, 5)), 6, null, 1_765_003_600_000L, 1_764_900_000_000L)
        assertEquals("circuits:2026-12-05,6,,1765003600000,1764900000000", c.line())
        assertEquals(c, RpeRating.parse(c.line()))
        assertEquals(LocalDate.of(2026, 12, 5), Rpe.circuitDate(c.id))
        assertNull(Rpe.circuitDate("1765000000000"))
        assertNull(RpeRating.parse("1765000000000,11,40,1765003600000"))
        // a line without the session's time: the id's time
        assertEquals(1_765_000_000_000L, RpeRating.parse("1765000000000,5,40,1765003600000")!!.at)
    }

    @Test fun openSessionsAreTheLastSevenDaysNotRated() {
        val today = wed
        val s1 = RpeSession("1", ms(today, 480), today, "Run", 40, 90)
        val s2 = RpeSession("2", ms(today.minusDays(6), 480), today.minusDays(6), "Ride", 60, 120)
        val s3 = RpeSession("3", ms(today.minusDays(7), 480), today.minusDays(7), "Walk", 30, 20)
        val open = Rpe.open(listOf(s2, s3, s1), listOf(RpeRating("2", 5, 120, 0L, 0L)), today)
        assertEquals(listOf("1"), open.map { it.id })
        assertEquals(listOf("1", "2"), Rpe.open(listOf(s2, s3, s1), emptyList(), today).map { it.id })
    }

    @Test fun circuitDayLoadCountsEachMinuteByZone() {
        val d = LocalDate.of(2026, 12, 8)
        val mins = mapOf(d to day(d))
        val run = CircuitRun(ms(d, 720), ms(d, 730), listOf("Squat"), listOf(10), listOf(10), null, null, null)
        assertEquals(30, Rpe.circuitLoad(listOf(run), mins, zone, z))
        val days = Rpe.circuitDays(listOf(run, run.copy(start = ms(d, 760), end = ms(d, 770))), mapOf(d to 30), zone)
        assertEquals(1, days.size)
        assertEquals("2 circuits", days[0].name)
        assertEquals(20, days[0].minutes)
        assertEquals(30, days[0].load)
        assertEquals(Rpe.circuitId(d), days[0].id)
        // no band minutes in the span: no load
        assertNull(Rpe.circuitLoad(listOf(run), emptyMap(), zone, z))
    }

    // ---------------------------------------------------------------- S1 the 80/20 check

    @Test fun walkMinutesFromSteps() {
        val steps = IntArray(40)
        for (i in 0 until 10) steps[i] = 100
        for (i in 11 until 20) steps[i] = 130
        for (i in 25 until 40) steps[i] = if (i == 30) 99 else 120
        val w = EasyHard.walkMask(steps)
        assertEquals(10, (0 until 10).count { w[it] })
        assertEquals(0, (11 until 20).count { w[it] })
        assertEquals(0, (25 until 40).count { w[it] })
        assertEquals(10, w.count { it })
        // a span's minutes, clipped to the day
        val m = EasyHard.spanMask(0L, 60, listOf(-120_000L to 300_000L, 1_830_000L to 1_890_000L, 3_540_000L to 9_000_000L))
        assertEquals(listOf(0, 1, 2, 3, 4, 30, 31, 59), m.indices.filter { m[it] })
    }

    @Test fun zoneSplitOfADay() {
        val d = LocalDate.of(2026, 12, 8)
        val x = EasyHard.day(day(d), ms(d, 0), listOf(span(d, 480, 540)), z.bounds[2], z.bounds[3])
        assertEquals(147, z.bounds[2])
        assertEquals(160, z.bounds[3])
        assertEquals(60, x.easy)
        assertEquals(15, x.moderate)
        assertEquals(5, x.hard)
        assertEquals(60, x.workoutMin)
        assertEquals(20, x.walkMin)
        assertEquals(75.0, x.easyPct, 1e-9)
        assertEquals("Mostly easy, as most endurance plans use", EasyHard.verdict(x))
    }

    @Test fun verdictBands() {
        fun w(e: Int, m: Int, h: Int) = EasyWeek(mon, e, m, h, e + m + h, 0, 3)
        assertEquals("Mostly easy, as most endurance plans use", EasyHard.verdict(w(48, 12, 4)))
        assertEquals("More moderate than the 80/20 pattern", EasyHard.verdict(w(70, 25, 5)))
        assertEquals("More moderate than the 80/20 pattern", EasyHard.verdict(w(36, 20, 4)))
        assertEquals("Mostly moderate and hard", EasyHard.verdict(w(59, 30, 11)))
        // under 60 minutes: too few to split
        assertNull(EasyHard.verdict(w(50, 5, 4)))
        assertTrue(w(50, 6, 4).enough)
    }

    @Test fun fourWeekViewStartsOnMondayAndStopsAtTheDayShown() {
        val d = LocalDate.of(2026, 12, 8)
        val prev = LocalDate.of(2026, 12, 1)
        val after = LocalDate.of(2026, 12, 10)
        val p = Minutes(prev, IntArray(1440) { if (it in 480 until 510) 150 else 70 }, IntArray(1440))
        val mins = mapOf(d to day(d), prev to p, after to day(after))
        val v = EasyHard.view(mins, listOf(span(d, 480, 540), span(prev, 480, 510), span(after, 480, 540)), z, wed, zone)
        assertEquals(4, v.weeks.size)
        assertEquals(mon, v.now.from)
        assertEquals(80, v.now.total)
        assertEquals(1, v.now.days)
        assertEquals(LocalDate.of(2026, 11, 30), v.weeks[2].from)
        assertEquals(30, v.weeks[2].moderate)
        assertFalse(v.weeks[2].enough)
        assertNull(EasyHard.verdict(v.weeks[2]))
        assertEquals(147, v.easyBelow)
        assertEquals(160, v.hardFrom)
    }

    // ---------------------------------------------------------------- S2 sameness

    @Test fun monotonyIsMeanOverPopulationSd() {
        val daily = (0 until 7).associate { wed.minusDays(6L - it) to (it + 1) * 10 }
        val s = Monotony.week(daily, wed)
        assertEquals(40.0, s.mean, 1e-9)
        assertEquals(20.0, s.sd, 1e-9)
        assertEquals(2.0, s.monotony!!, 1e-9)
        assertFalse(s.flat)
        assertEquals(8, s.weeks.size)
        assertEquals(wed, s.weeks.last().first)
        assertEquals(2.0, s.weeks.last().second!!, 1e-9)
        assertNull(s.weeks.first().second)
        // days without band minutes count 0: 4 days of 40 and 3 rest days
        val four = (0 until 4).associate { wed.minusDays(it.toLong()) to 40 }
        val r = Monotony.week(four, wed)
        assertEquals(4, r.have)
        assertEquals(4.0 / Math.sqrt(12.0), r.monotony!!, 1e-9)
    }

    @Test fun monotonyWithSdZeroAndTooFewDays() {
        val same = (0 until 7).associate { wed.minusDays(it.toLong()) to 50 }
        val s = Monotony.week(same, wed)
        assertEquals(0.0, s.sd, 1e-9)
        assertNull(s.monotony)
        assertTrue(s.same)
        assertTrue(s.flat)
        val few = (0 until 3).associate { wed.minusDays(it.toLong()) to 50 }
        val f = Monotony.week(few, wed)
        assertFalse(f.shown)
        assertEquals(3, f.have)
        assertNull(f.monotony)
        // a flat week above 2
        val flat = (0 until 7).associate { wed.minusDays(it.toLong()) to if (it == 0) 60 else 50 }
        val fl = Monotony.week(flat, wed)
        assertTrue(fl.monotony!! > 2.0)
        assertTrue(fl.flat)
        assertFalse(fl.same)
    }

    // ---------------------------------------------------------------- S3 fitness, fatigue and form

    @Test fun runningAveragesAgainstHandWorkedValues() {
        val r = FreshMath.run(listOf(70.0, 0.0), 35.0, 35.0)
        assertEquals(35.833333, r[0].first, 1e-6)
        assertEquals(40.0, r[0].second, 1e-9)
        assertEquals(34.980159, r[1].first, 1e-6)
        assertEquals(34.285714, r[1].second, 1e-6)
        assertEquals(0.694444, r[1].first - r[1].second, 1e-6)
    }

    @Test fun freshLinesAndTheForwardDays() {
        val first = wed.minusDays(49)
        val daily = (0 until 50).associate { first.plusDays(it.toLong()) to 42 }
        val f = FreshMath.fresh(daily, wed, emptySet())!!
        assertEquals(50, f.days)
        assertTrue(f.enough)
        assertEquals(42.0, f.seed, 1e-9)
        assertEquals(50, f.past.size)
        assertEquals(42.0, f.now.fit, 1e-9)
        assertEquals(42.0, f.now.fat, 1e-9)
        assertEquals(0.0, f.now.form, 1e-9)
        // if you rested: 1/42 and 1/7 of the way to 0
        assertEquals(28, f.rest.size)
        assertEquals(41.0, f.rest[0].fit, 1e-9)
        assertEquals(36.0, f.rest[0].fat, 1e-9)
        assertEquals(5.0, f.rest[0].form, 1e-9)
        assertEquals(wed.plusDays(1), f.rest[0].date)
        // the usual week of 42 a day keeps both at 42
        assertEquals(28, f.usual.size)
        assertEquals(42.0, f.usual.last().fit, 1e-9)
        assertEquals(List(7) { 42.0 }, f.week)
        // fewer than 42 days: not enough
        val short = (0 until 10).associate { wed.minusDays(it.toLong()) to 42 }
        assertFalse(FreshMath.fresh(short, wed, emptySet())!!.enough)
        assertNull(FreshMath.fresh(emptyMap(), wed, emptySet()))
    }

    @Test fun seedIsTheFirstSixWeeksAverageAndGapsCountZero() {
        val first = wed.minusDays(49)
        val daily = (0 until 50).associate { first.plusDays(it.toLong()) to if (it < 42) 30 else 60 }
        assertEquals(30.0, FreshMath.fresh(daily, wed, emptySet())!!.seed, 1e-9)
        val gap = mapOf(wed.minusDays(2) to 70, wed to 70)
        val g = FreshMath.fresh(gap, wed, emptySet())!!
        assertEquals(3, g.days)
        assertEquals(140.0 / 3, g.seed, 1e-9)
    }

    @Test fun usualWeekLeavesTaggedDaysOut() {
        val mondays = listOf(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 30), mon)
        val daily = mondays.associateWith { if (it == LocalDate.of(2026, 11, 30)) 100 else 40 }
        val first = mondays.first()
        assertEquals(55.0, FreshMath.usualWeek(daily, wed, first, emptySet())[0], 1e-9)
        assertEquals(40.0, FreshMath.usualWeek(daily, wed, first, setOf(LocalDate.of(2026, 11, 30)))[0], 1e-9)
        assertEquals(0.0, FreshMath.usualWeek(daily, wed, first, emptySet())[1], 1e-9)
    }

    @Test fun easingOffDay() {
        val now = FreshPt(wed, 42.0, 42.0)
        val week = List(7) { 42.0 }
        // 30 days ahead: 14 days of rest give the highest form (42 x (41/42^14 - 6/7^14))
        val e = FreshMath.ease(now, wed.plusDays(30), week)!!
        assertEquals(14, e.restDays)
        assertEquals(wed.plusDays(16), e.start)
        assertEquals(42.0 * (Math.pow(41.0 / 42, 14.0) - Math.pow(6.0 / 7, 14.0)), e.form, 1e-9)
        assertEquals(0.0, e.keepForm, 1e-9)
        // 10 days ahead: rest from tomorrow
        val near = FreshMath.ease(now, wed.plusDays(10), week)!!
        assertEquals(wed.plusDays(1), near.start)
        assertEquals(9, near.restDays)
        // tomorrow: nothing to ease
        val next = FreshMath.ease(now, wed.plusDays(1), week)!!
        assertEquals(0, next.restDays)
        assertEquals(0.0, next.form, 1e-9)
        // outside 1 to 120 days: none
        assertNull(FreshMath.ease(now, wed, week))
        assertNull(FreshMath.ease(now, wed.plusDays(121), week))
        assertNotNull(FreshMath.ease(now, wed.plusDays(120), week))
    }

    // ---------------------------------------------------------------- S9 sweat rate

    @Test fun sweatArithmeticAndTheTooSmallRule() {
        val c = Sweat.calc(70.0, 69.2, 500, 60)
        assertNull(c.problem)
        assertEquals(1.3, c.lph!!, 1e-9)
        assertEquals(0.8, c.lossKg, 1e-9)
        val small = Sweat.calc(70.0, 69.95, 0, 60)
        assertNull(small.lph)
        assertTrue(small.problem!!.contains("too small to read on a home scale"))
        assertEquals(0.35, Sweat.calc(70.0, 69.95, 300, 60).lph!!, 1e-9)
        assertTrue(Sweat.calc(70.0, 70.5, 200, 60).problem!!.contains("weighed more"))
        assertNotNull(Sweat.calc(70.0, 69.0, 0, 5).problem)
        assertEquals(70.4, Sweat.kg("70,4")!!, 1e-9)
        assertNull(Sweat.kg("5"))
        assertNull(Sweat.kg("abc"))
    }

    @Test fun drinkPlan() {
        // 2 % of 70 kg over 2 hours = 700 ml an hour allowed
        assertEquals(600, Sweat.plan(1.3, 70.0))
        assertEquals(300, Sweat.plan(1.0, 70.0))
        assertEquals(550, Sweat.plan(1.234, 70.0))
        assertEquals(0, Sweat.plan(0.5, 70.0))
    }

    @Test fun sweatInputsFromHealthConnectAndTyped() {
        val d = LocalDate.of(2026, 12, 8)
        val start = ms(d, 480)
        val end = start + 62 * 60_000L
        val w = Workout("run", null, Instant.ofEpochMilli(start), Instant.ofEpochMilli(end))
        val weighs = listOf(
            ScaleWeighIn(start - 20 * 60_000L, 70.4, false), ScaleWeighIn(start - 40 * 60_000L, 71.0, false),
            ScaleWeighIn(start - 5 * 60_000L, 72.0, true), ScaleWeighIn(end + 30 * 60_000L, 69.6, false),
            ScaleWeighIn(end + 90 * 60_000L, 69.0, false),
        )
        val draft = SweatDraft(workout = start, drunkMl = 500)
        val i = Sweat.inputs(draft, listOf(w), weighs)
        assertEquals(SweatSide(70.4, start - 20 * 60_000L, true), i.before)
        assertEquals(SweatSide(69.6, end + 30 * 60_000L, true), i.after)
        assertEquals(62, i.minutes)
        assertEquals(start + 31 * 60_000L, Sweat.mid(i))
        val c = Sweat.calc(i)!!
        assertEquals(1.3 / (62 / 60.0), c.lph!!, 1e-9)
        val r = Sweat.result(i, c, 24.0, 0L)!!
        assertEquals(start, r.t)
        assertEquals(Sweat.KEY, r.key)
        assertEquals(1.26, r.value, 1e-9)
        assertEquals("temp 24.0 C; 62 min; drank 500 ml", r.extra)
        // typed wins over Health Connect
        val typed = Sweat.inputs(draft.copy(beforeKg = 70.0, beforeT = start - 600_000L), listOf(w), weighs)
        assertEquals(SweatSide(70.0, start - 600_000L, false), typed.before)
        // typed minutes: the middle from the weigh-in times
        val t = ms(d, 600)
        val m = Sweat.inputs(SweatDraft(70.0, t, null, 60, 0, 69.5, t + 80 * 60_000L), emptyList(), emptyList())
        assertEquals(60, m.minutes)
        assertEquals(t + 40 * 60_000L, Sweat.mid(m))
        assertEquals(t + 30 * 60_000L, Sweat.mid(m.copy(after = null)))
        assertNull(Sweat.calc(m.copy(after = null)))
    }

    @Test fun sweatExtraAndDraftRoundTrip() {
        assertEquals(Triple(24.0, 62, 500), Sweat.parseExtra(Sweat.extra(24.0, 62, 500)))
        assertEquals("temp not known; 45 min; drank 0 ml", Sweat.extra(null, 45, 0))
        assertEquals(Triple(null, 45, 0), Sweat.parseExtra(Sweat.extra(null, 45, 0)))
        assertEquals(-3.5, Sweat.parseExtra(Sweat.extra(-3.5, 30, 250)).first!!, 1e-9)
        val dr = SweatDraft(70.4, 1_765_000_000_000L, 1_765_000_600_000L, null, 500, 69.6, 1_765_004_000_000L)
        assertEquals(dr, SweatDraft.parse(dr.json()))
        assertEquals(SweatDraft(typedMin = 45), SweatDraft.parse(SweatDraft(typedMin = 45).json()))
        assertNull(SweatDraft.parse("not json"))
    }

    // ---------------------------------------------------------------- S11 the week sketch

    /** Six weeks of Mondays (100), Wednesdays (60) and Saturdays (120) before Monday [mon]. */
    private fun weeks(): List<PlanSession> = (1..6).flatMap { k ->
        val m = mon.minusWeeks(k.toLong())
        listOf(PlanSession(m, 100), PlanSession(m.plusDays(2), 60), PlanSession(m.plusDays(5), 120))
    }

    @Test fun usualDaysAreThreeOfTheLastSixWeeks() {
        val s = weeks()
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.SATURDAY), Sketcher.usualDays(s, mon, emptySet()))
        val tue2 = s + PlanSession(mon.minusDays(6), 50) + PlanSession(mon.minusDays(13), 50)
        assertFalse(DayOfWeek.TUESDAY in Sketcher.usualDays(tue2, mon, emptySet()))
        assertTrue(DayOfWeek.TUESDAY in Sketcher.usualDays(tue2 + PlanSession(mon.minusDays(20), 50), mon, emptySet()))
        // tagged days are left out
        val tags = (1..4).map { mon.minusWeeks(it.toLong()).plusDays(2) }.toSet()
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY), Sketcher.usualDays(s, mon, tags))
        assertEquals(4, Sketcher.sketch(s, mon, tags, null, null, 0L).tagged)
    }

    @Test fun sketchWithNoRuleInTheWay() {
        val k = Sketcher.sketch(weeks(), mon, emptySet(), 70, 1.0, 0L)
        assertEquals(LocalDate.of(2026, 12, 5), k.lastHard)
        assertEquals(120, k.hardEdge)
        assertEquals(2, k.hard)
        assertEquals(
            listOf(SketchKind.HARD, SketchKind.REST, SketchKind.STEADY, SketchKind.REST, SketchKind.REST, SketchKind.HARD, SketchKind.REST),
            k.days.map { it.kind },
        )
        assertEquals("Not one of your usual training days", k.days[1].why)
        assertEquals("One of your usual training days", k.days[2].why)
    }

    @Test fun lowReadinessMovesTheHardDayAndSaysWhy() {
        val k = Sketcher.sketch(weeks(), mon, emptySet(), 40, 1.0, 0L)
        assertEquals(SketchKind.EASY, k.days[0].kind)
        assertEquals("Moved to Wednesday: readiness low today (40, under 50)", k.days[0].why)
        assertEquals(SketchKind.HARD, k.days[2].kind)
        assertEquals("Moved from today: readiness low today (40, under 50)", k.days[2].why)
        assertEquals(SketchKind.HARD, k.days[5].kind)
        // no usual day free after it: no hard day
        val only = (1..6).map { PlanSession(mon.minusWeeks(it.toLong()), 100) }
        val n = Sketcher.sketch(only, mon, emptySet(), 40, 1.0, 0L)
        assertEquals(SketchKind.EASY, n.days[0].kind)
        assertEquals("No hard day: readiness low today (40, under 50), and no usual day free after it this week", n.days[0].why)
        assertEquals(0, n.days.count { it.kind == SketchKind.HARD })
    }

    @Test fun noHardDayWithin48HoursOfTheLastHardSession() {
        val s = weeks() + PlanSession(mon.minusDays(1), 150)
        val k = Sketcher.sketch(s, mon, emptySet(), 70, 1.0, 0L)
        assertEquals(mon.minusDays(1), k.lastHard)
        assertEquals(SketchKind.EASY, k.days[0].kind)
        assertEquals("Moved to Wednesday: within 48 hours of the hard session on Sun 6 Dec", k.days[0].why)
        assertEquals(SketchKind.HARD, k.days[2].kind)
    }

    @Test fun loadRatioOverOnePointThreeGivesOneHardDay() {
        val k = Sketcher.sketch(weeks(), mon, emptySet(), 70, 1.4, 0L)
        assertEquals(1, k.hard)
        assertEquals(1, k.days.count { it.kind == SketchKind.HARD })
        assertEquals(SketchKind.HARD, k.days[5].kind)
        assertEquals(SketchKind.STEADY, k.days[0].kind)
        // no usual days yet: no sketch
        val none = Sketcher.sketch(weeks().take(3), mon, emptySet(), 70, 1.0, 0L)
        assertTrue(none.days.isEmpty())
        assertEquals(3, none.sessions6)
    }

    @Test fun keptSketchShowsAMoveAndRoundTrips() {
        val first = Sketcher.sketch(weeks(), mon, emptySet(), 70, 1.0, 0L)
        val later = Sketcher.withWas(Sketcher.sketch(weeks(), mon, emptySet(), 40, 1.0, 0L), first.days)
        assertEquals(SketchKind.HARD, later.days[0].was)
        assertEquals(SketchKind.STEADY, later.days[2].was)
        assertNull(later.days[1].was)
        assertEquals(later.days, Training.sketchOf(Training.sketchJson(later.days, 5L)))
        assertEquals(wed.plusDays(30), Training.eventOf(Training.eventJson(wed.plusDays(30))))
        assertEquals("tomorrow", Sketcher.dayWord(mon.plusDays(1), mon))
        assertEquals("Friday", Sketcher.dayWord(mon.plusDays(4), mon))
    }

    // ---------------------------------------------------------------- joined up

    @Test fun computeJoinsItUp() {
        val d = LocalDate.of(2026, 12, 8)
        val mins = mapOf(d to day(d))
        val run = CircuitRun(ms(d, 720), ms(d, 730), listOf("Squat"), listOf(10), listOf(10), null, null, null)
        val i = TrainIn(mins, listOf(span(d, 480, 540)), listOf(run), z, wed, wed, zone, emptySet(), 70, 1.0, 0L)
        val o = Training.compute(i)
        assertFalse(o.noZones)
        assertEquals(80, o.split!!.now.total)
        assertEquals(1, o.same!!.have)
        assertEquals(30, o.circuitLoads[d])
        assertNotNull(o.sketch)
        assertTrue(o.sketch!!.days.isEmpty())
        assertEquals(2, o.sketch!!.sessions6)
        // a past day: no sketch
        assertNull(Training.compute(TrainIn(mins, emptyList(), emptyList(), z, d, wed, zone, emptySet(), null, null, 0L)).sketch)
        // no zones: nothing to split
        assertTrue(Training.compute(TrainIn(mins, emptyList(), emptyList(), null, wed, wed, zone, emptySet(), null, null, 0L)).noZones)
    }
}
