package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt
import kotlin.math.sin

/** 4.4 games (Games.kt): K1-K6 logic on made-up readings, steps, fixes, taps, days and app traces. */
class GamesTest {
    private val t0 = 1_700_000_000_000L
    private val z = Zones(35, 60) // bounds 123, 135, 148, 160, 173

    private class Clock(var t: Long)

    private fun env(c: Clock, ui: UiState = UiState(), buzz: (LongArray) -> Unit = {}, prefs: MutableMap<String, String> = mutableMapOf()) = LabEnv(
        ui = { ui }, now = { c.t }, buzz = buzz, pref = { prefs[it] }, setPref = { k, v -> if (v == null) prefs.remove(k) else prefs[k] = v },
    )

    // ---------------------------------------------------------------- K1

    @Test fun keepBandFromZones() {
        assertEquals(KeepBand(135, 147, "Zone 2"), KeepBand.of(z, 2, 0))
        assertEquals(KeepBand(136, 146, "Zone 2 ±5"), KeepBand.of(z, 2, 5))
        assertEquals(KeepBand(150, 156, "Zone 3 ±3"), KeepBand.of(z, 3, 3)) // zone 3 = 148-159, middle 153
        assertEquals(KeepBand(136, 146, "Zone 2 ±5"), KeepBand.parse(KeepBand.of(z, 2, 5).arg()))
        assertNull(KeepBand.parse("150:152:x"))
        assertNull(KeepBand.parse("nonsense"))
    }

    @Test fun countsSecondsAndStreaks() {
        val b = KeepBand(120, 130, "b")
        val v = arrayOf<Double?>(119.0, 120.0, 125.0, 130.0, 131.0, null, 125.0, 126.0, 127.0, 128.0)
        val (inn, cur, best) = ZoneKeepTest.count(v, b)
        assertEquals(7, inn)
        assertEquals(4, cur)
        assertEquals(4, best)
        assertEquals(KeepNow.ABOVE, ZoneKeepTest.where(131, b))
        assertEquals(KeepNow.BELOW, ZoneKeepTest.where(119, b))
        assertEquals(KeepNow.NONE, ZoneKeepTest.where(null, b))
        assertEquals(5, ZoneKeepTest.nextWidth(0))
        assertEquals(3, ZoneKeepTest.nextWidth(5))
        assertNull(ZoneKeepTest.nextWidth(3))
    }

    @Test fun zoneKeeperFullRunKeepsSecondsInBand() {
        val c = Clock(t0)
        val buzzes = ArrayList<LongArray>()
        val t = ZoneKeepTest(env(c, buzz = { buzzes += it }), "120:130:Zone 2")
        t.start(t0)
        for (s in 0 until 300) {
            c.t = t0 + s * 1000L + 500
            t.onBpm(c.t, if (s in 100 until 130) 138 else 125, emptyList())
            t.onTick(c.t)
        }
        c.t = t0 + 300_000L
        t.onTick(c.t)
        assertTrue(t.done)
        val r = t.view()
        assertEquals(270, r.secsIn)
        assertEquals(170, r.longest)
        assertFalse(r.stoppedEarly)
        val kept = t.results().single()
        assertEquals(GameKeys.ZONE, kept.key)
        assertEquals(270.0, kept.value, 0.0)
        assertTrue(kept.extra.contains("longest streak 2:50"))
        // one buzz leaving the band, one coming back
        assertEquals(2, buzzes.size)
    }

    @Test fun zoneKeeperStoppedEarlyKeepsNothing() {
        val c = Clock(t0)
        val t = ZoneKeepTest(env(c), "120:130:Zone 2")
        t.start(t0)
        for (s in 0 until 100) { c.t = t0 + s * 1000L; t.onBpm(c.t, 125, emptyList()) }
        t.stop(c.t)
        assertTrue(t.done)
        assertTrue(t.view().stoppedEarly)
        assertTrue(t.results().isEmpty())
    }

    @Test fun zoneKeeperNeedsReadings() {
        val c = Clock(t0)
        val t = ZoneKeepTest(env(c), "120:130:Zone 2")
        t.start(t0)
        for (s in 0 until 300 step 10) { c.t = t0 + s * 1000L; t.onBpm(c.t, 125, emptyList()) }
        c.t = t0 + 300_500; t.onTick(c.t)
        assertTrue(t.done)
        assertTrue(t.results().isEmpty())
        // a reading older than 10 s is not "now"
        assertNull(t.view().bpm)
    }

    // ---------------------------------------------------------------- K2

    @Test fun chaseTargets() {
        val p = ChaseTarget.parse("pace:360")!!
        assertEquals(ChaseMode.PACE, p.mode)
        assertEquals(1000.0 / 360, p.speed(), 1e-9)
        val c = ChaseTarget.parse("cadence:160")!!
        assertEquals(2.0, c.speed(), 1e-9) // 160 × 0.75 ÷ 60
        assertNull(ChaseTarget.parse("pace:20"))
        assertNull(ChaseTarget.parse("swim:5"))
        assertEquals("cadence:160", c.arg())
    }

    @Test fun cadenceFromSteps() {
        val steps = (0 until 20).map { t0 + it * 375L } // 160 a minute
        assertEquals(160, PursuerTest.cadence(steps, steps.last()))
        assertEquals(0, PursuerTest.cadence(steps, steps.last() + 4_000))
        assertEquals(0, PursuerTest.cadence(steps.take(2), steps[1]))
        assertEquals(50.0, PursuerTest.step(40.0, 3.0, 2.0, 10.0), 1e-9)
        assertEquals(PursuerTest.MAX_GAP, PursuerTest.step(95.0, 4.0, 2.0, 10.0), 1e-9)
        assertEquals(0.0, PursuerTest.step(5.0, 0.0, 2.0, 10.0), 1e-9)
    }

    @Test fun pursuerCatchesAStandingRunner() {
        val c = Clock(t0)
        val drones = ArrayList<Float?>()
        GameAudio.drone = { drones += it }
        try {
            val t = PursuerTest(env(c), "cadence:160")
            assertTrue(t.keepAlive)
            assertEquals(PursuerTest.STEP_SENSOR, t.sensors.single())
            t.start(t0)
            var s = 0
            while (!t.done && s < 200) { s++; c.t = t0 + s * 1000L; t.onTick(c.t) }
            // 10 s of grace, then 50 m at 2 m/s
            assertEquals(34, t.view().caughtAt)
            assertTrue(t.results().isEmpty()) // under a minute
            assertNull(drones.last())
            assertTrue(drones.filterNotNull().last() > 0.4f)
        } finally { GameAudio.drone = {} }
    }

    @Test fun pursuerFallsBackWhileYouAreFaster() {
        val c = Clock(t0)
        val t = PursuerTest(env(c), "cadence:150")
        t.start(t0)
        var nextStep = t0
        for (s in 1..120) {
            val end = t0 + s * 1000L
            // 170 steps a minute
            while (nextStep <= end) { c.t = nextStep; t.onSensor(PursuerTest.STEP_SENSOR, 0, floatArrayOf(1f)); nextStep += 60_000 / 170 }
            c.t = end
            t.onTick(end)
        }
        val r = t.view()
        assertFalse(r.done)
        assertTrue(r.gapM > 60)
        t.stop(c.t)
        val kept = t.results().single()
        assertEquals(120.0, kept.value, 0.0)
        assertTrue(kept.extra.contains("stopped with a"))
    }

    @Test fun pursuerPaceFromGps() {
        val c = Clock(t0)
        val t = PursuerTest(env(c), "pace:400") // 2.5 m/s
        assertTrue(t.needsFix)
        t.start(t0)
        assertTrue(t.view().waitingGps)
        // 3 m/s north, a fix a second
        for (s in 0..90) {
            c.t = t0 + s * 1000L
            t.onFix(LabFix(c.t, 46.5 + s * 3.0 / 111_195.0, 9.5, 5f, 3f, null))
            t.onTick(c.t)
        }
        val r = t.view()
        assertFalse(r.waitingGps)
        assertEquals(3.0, r.speed!!, 0.2)
        assertTrue(r.gapM > PursuerTest.START_GAP)
    }

    @Test fun droneGrowsAsTheMarkerNears() {
        val far = DroneMath.tone(0f); val near = DroneMath.tone(1f)
        assertTrue(near.hz > far.hz && near.amp > far.amp && near.throbHz > far.throbHz)
        assertEquals(near, DroneMath.tone(3f))
    }

    // ---------------------------------------------------------------- K4

    @Test fun reactionCountsHitsEarlyAndMissed() {
        val c = Clock(t0)
        val ui = UiState(history = BandDay(source = null, excluded = emptyMap(), readAt = Instant.ofEpochMilli(t0), sleepMin = 431, restingHr = 57))
        val t = ReactionTest(env(c, ui), seed = 7)
        t.start(t0)
        val ms = listOf(240, 260, 300, 280, 250, 2_000, 60)
        for (m in ms) {
            val at = t.view().nextAt
            assertTrue(at > c.t)
            val tap = at + m
            c.t = tap
            t.act(ReactionTest.hit(m.toLong(), tap))
        }
        // a tap while waiting is early and puts the change off
        val before = t.view().nextAt
        c.t = before - 500
        t.act(ReactionTest.early(c.t))
        assertTrue(t.view().nextAt >= c.t + ReactionTest.MIN_GAP_MS)
        val r = t.view()
        assertEquals(listOf(240, 260, 300, 280, 250), r.hits)
        assertEquals(2, r.early) // the 60 ms guess and the tap while waiting
        assertEquals(1, r.missed)
        assertEquals(260, r.median)
        // no tap at all: missed on the tick
        val at = r.nextAt
        c.t = at + 2_000
        t.onTick(c.t)
        assertEquals(2, t.view().missed)
        c.t = t0 + 60_000
        t.onTick(c.t)
        assertTrue(t.done)
        val kept = t.results().single()
        assertEquals(260.0, kept.value, 0.0)
        assertEquals(431 to 57, ReactionTest.context(kept))
    }

    @Test fun reactionNeedsFiveTapsAndAFullMinute() {
        val c = Clock(t0)
        val t = ReactionTest(env(c), seed = 3)
        t.start(t0)
        repeat(3) { val at = t.view().nextAt; c.t = at + 250; t.act(ReactionTest.hit(250, c.t)) }
        c.t = t0 + 60_000; t.onTick(c.t)
        assertTrue(t.results().isEmpty())
        val u = ReactionTest(env(c), seed = 3)
        c.t = t0; u.start(t0)
        repeat(6) { val at = u.view().nextAt; c.t = at + 250; u.act(ReactionTest.hit(250, c.t)) }
        u.stop(c.t)
        assertTrue(u.results().isEmpty())
    }

    @Test fun reactionScatterUsesTriesWithSleep() {
        val rs = (0 until 8).map { i -> LabResult(t0 + i * 86_400_000L, GameKeys.REACTION, 250.0 + i, if (i % 2 == 0) "6 taps; slept ${400 + i * 10} min; resting 58 bpm" else "6 taps") } +
            LabResult(t0, GameKeys.ZONE, 200.0)
        val pts = ReactionTest.scatter(rs)
        assertEquals(4, pts.size)
        assertEquals(400 / 60.0, pts.first().first, 1e-9)
        assertEquals(250.0, pts.first().second, 0.0)
    }

    @Test fun reactionSleepReadsAsHoursAndMinutes() {
        assertEquals("slept 7 h 11 m", ReactionTest.slept(431))
        assertEquals("slept 45 min", ReactionTest.slept(45))
        assertEquals(431 to 57, ReactionTest.context(LabResult(t0, GameKeys.REACTION, 260.0, "9 taps; ${ReactionTest.slept(431)}; resting 57 bpm")))
        assertEquals(462 to null, ReactionTest.context(LabResult(t0, GameKeys.REACTION, 260.0, "9 taps; slept 462 min")))
    }

    // ---------------------------------------------------------------- K6

    @Test fun smoothWavesBendLittle() {
        val smooth = List(120) { (70 + 4 * sin(2 * Math.PI * it / 10.9)).roundToInt() as Int? }
        val jagged = List(120) { (70 + if (it % 2 == 0) 3 else -3) as Int? }
        val bs = SurferTest.bend(smooth)!!.first
        val bj = SurferTest.bend(jagged)!!.first
        assertTrue(bs < 1.0)
        assertEquals(12.0, bj, 1e-9)
        assertEquals(0, SurferTest.smoothness(bj))
        assertEquals(100, SurferTest.smoothness(0.0))
        assertEquals(50, SurferTest.smoothness(1.5))
        assertNull(SurferTest.bend(listOf(70, null, 71, null)))
    }

    @Test fun surferKeepsAFullRun() {
        val c = Clock(t0)
        val t = SurferTest(env(c))
        t.start(t0)
        for (s in 0 until 120) { c.t = t0 + s * 1000L + 200; t.onBpm(c.t, (68 + 3 * sin(2 * Math.PI * s / 10.9)).roundToInt(), emptyList()) }
        c.t = t0 + 120_000; t.onTick(c.t)
        assertTrue(t.done)
        val r = t.view()
        assertNotNull(r.smooth)
        assertTrue(r.smooth!! > 60)
        assertEquals(GameKeys.SURFER, t.results().single().key)
        val e = SurferTest(env(c))
        c.t = t0; e.start(t0)
        for (s in 0 until 50) { c.t = t0 + s * 1000L; e.onBpm(c.t, 70, emptyList()) }
        e.stop(c.t)
        assertTrue(e.view().stoppedEarly)
        assertTrue(e.results().isEmpty())
    }

    // ---------------------------------------------------------------- bests

    @Test fun personalBests() {
        val rs = listOf(
            LabResult(1, GameKeys.REACTION, 280.0), LabResult(2, GameKeys.REACTION, 250.0), LabResult(3, GameKeys.REACTION, 245.0),
            LabResult(1, GameKeys.ZONE, 200.0), LabResult(2, GameKeys.ZONE, 260.0), LabResult(3, GameKeys.ZONE, 240.0),
        )
        assertEquals(245.0, GameKeys.best(GameKeys.REACTION, rs)!!.value, 0.0)
        assertEquals(260.0, GameKeys.best(GameKeys.ZONE, rs)!!.value, 0.0)
        assertTrue(GameKeys.isNewBest(rs[2], rs))
        assertFalse(GameKeys.isNewBest(rs[5], rs))
        assertFalse(GameKeys.isNewBest(rs[0], rs)) // nothing earlier to beat
        assertEquals(4, GameMetrics.all.size)
        assertTrue(GameMetrics.all.all { it.lab })
        // 4.14b: the five session games (Arcade.kt) follow the four of 3.x in Heart tests > Games.
        assertEquals(setOf("zonekeep", "pursuer", "reaction", "surfer") + ArcadeTests.IDS, LabKinds.games.map { it.id }.toSet())
        assertTrue(LabKinds.games.all { k -> (GameMetrics.all + ArcadeMetrics.all).any { it.key == k.key } })
        assertTrue("zonekeep" in LabTests.BAND && "surfer" in LabTests.BAND && "pursuer" !in LabTests.BAND)
    }

    // ---------------------------------------------------------------- K3

    private val mon = LocalDate.of(2026, 11, 30)

    private fun days(n: Int, steps: (Int) -> Int? = { 8000 + (it % 5) * 400 }, zone: (Int) -> Int? = { 20 + it % 3 * 5 }, bed: (Int) -> Int? = { 300 + (it % 4) * 10 }) =
        (1..n).map { k -> val d = mon.minusDays(k.toLong()); GameDay(d, steps(k), zone(k), bed(k)) }

    @Test fun goalsFromYourOwnFourWeeks() {
        val p = Challenges.plan(mon, days(28))!!
        assertEquals(listOf(GoalKind.STEPS, GoalKind.ZONE, GoalKind.BED), p.goals.map { it.kind })
        val steps = p.goals[0]
        // median of 8000..9600 in steps of 400 = 8800; + 5 % = 9240 -> 9500
        assertEquals(9500, steps.target)
        assertEquals(4, steps.times)
        val zoneG = p.goals[1]
        assertEquals(1, zoneG.times)
        assertTrue(zoneG.target >= 30 && zoneG.target % 10 == 0)
        val bed = p.goals[2]
        // median bedtime 310-320 after 18:00 (23:10-23:20) -> 23:15 or 23:00
        assertTrue(bed.target in listOf(300, 315))
        assertEquals("In bed by ${Fmt.clock(18 * 60 + bed.target)} on 5 nights", bed.title())
        assertEquals(p, WeekPlan.parse(p.copy(goals = p.goals.map { it.copy(how = "") }).code())?.let { q -> q.copy(goals = q.goals.zip(p.goals).map { (a, b) -> a.copy(how = b.how) }) })
    }

    @Test fun goalsWaitForTwoWeeksAndFillGaps() {
        assertNull(Challenges.plan(mon, days(10)))
        assertEquals(10, Challenges.dataDays(mon, days(10)))
        val noBed = Challenges.plan(mon, days(20, bed = { null }))!!
        assertEquals(listOf(GoalKind.STEPS, GoalKind.ZONE, GoalKind.BREATHE), noBed.goals.map { it.kind })
        val noZones = Challenges.plan(mon, days(20, zone = { null }))!!
        assertEquals(listOf(GoalKind.STEPS, GoalKind.BED, GoalKind.BREATHE), noZones.goals.map { it.kind })
    }

    @Test fun progressAndBadges() {
        val plan = WeekPlan(mon, listOf(WeekGoal(GoalKind.STEPS, 9000, 4), WeekGoal(GoalKind.ZONE, 150, 1), WeekGoal(GoalKind.BED, 300, 5)))
        val week = (0 until 7).map { k ->
            GameDay(mon.plusDays(k.toLong()), steps = if (k < 5) 9500 else 4000, zoneMin = 25, bedMin = if (k % 2 == 0) 290 else 330)
        } + GameDay(mon.minusDays(1), steps = 20000, zoneMin = 500, bedMin = 0)
        val p = Challenges.progress(plan, week)
        assertEquals(listOf(5, 175, 4), p.goals.map { it.done })
        assertEquals(listOf(true, true, false), p.goals.map { it.met })
        val b = Challenges.badge(p)
        assertEquals(listOf(GoalKind.STEPS, GoalKind.ZONE), b.met)
        assertEquals(3, b.of)
        assertEquals(b, WeekBadge.parse(b.code()))
        assertEquals(listOf(b), WeekBadge.list(WeekBadge.join(listOf(b))))
        // the next Monday: the kept week becomes a badge and a new plan is set
        val next = mon.plusDays(7)
        val hist = days(28) + week
        val (np, bs, n) = Challenges.roll(next.plusDays(2), plan, emptyList(), hist)
        assertEquals(next, np!!.monday)
        assertEquals(mon, bs.single().monday)
        assertTrue(n >= 14)
        // the same week again: no second badge, the same plan
        val (again, bs2, _) = Challenges.roll(next.plusDays(3), np.copy(goals = np.goals.map { it.copy(done = 0) }), bs, hist)
        assertEquals(np.goals.map { it.code() }, again!!.goals.map { it.code() })
        assertEquals(1, bs2.size)
    }

    @Test fun bedtimeAfterSix() {
        val zone = ZoneOffset.UTC
        assertEquals(310, Challenges.bedMin(Instant.parse("2026-11-29T23:10:00Z"), zone))
        assertEquals(400, Challenges.bedMin(Instant.parse("2026-11-30T00:40:00Z"), zone))
        assertEquals(mon, Challenges.monday(LocalDate.of(2026, 12, 6)))
        assertEquals(mon, Challenges.monday(mon))
    }

    // ---------------------------------------------------------------- K5

    @Test fun appInFront() {
        val ev = listOf(
            UseEv(1, Foreground.RESUMED, "a.trade"), UseEv(5, Foreground.PAUSED, "a.trade"), UseEv(6, Foreground.RESUMED, "b.chat"),
        )
        assertEquals("b.chat", Foreground.of(ev, null))
        assertEquals("a.trade", Foreground.of(ev.take(1), null))
        assertNull(Foreground.of(ev.take(2), null))
        assertNull(Foreground.of(listOf(UseEv(9, Foreground.SCREEN_OFF, "")), "a.trade"))
        assertEquals("a.trade", Foreground.of(emptyList(), "a.trade"))
        // a pause of another app does not clear the one in front
        assertEquals("a.trade", Foreground.of(listOf(UseEv(1, Foreground.RESUMED, "a.trade"), UseEv(2, Foreground.PAUSED, "b.chat")), null))
    }

    @Test fun tiltGuardOffersAfterThreeMinutesWellAbove() {
        val g = TiltGuard()
        val chosen = mapOf("a.trade" to "Trade")
        var alerts = 0
        var t = t0
        // 3 minutes at usual + 25 in the chosen app
        for (i in 0..18) { t = t0 + i * 10_000L; if (g.feed(t, "a.trade", chosen, 100, 75).alert) alerts++ }
        assertEquals(1, alerts)
        // still high: no second offer within 20 minutes
        for (i in 19..60) { t = t0 + i * 10_000L; if (g.feed(t, "a.trade", chosen, 100, 75).alert) alerts++ }
        assertEquals(1, alerts)
        // a reading under the line starts the count again
        assertEquals(0, g.feed(t + 10_000, "a.trade", chosen, 80, 75).aboveS)
        // another app: no offer, and the stretch in the chosen app is kept
        val out = g.feed(t + 20_000, "b.chat", chosen, 120, 75)
        assertFalse(out.alert)
        val s = out.ended!!
        assertEquals("Trade", s.label)
        assertEquals(100, s.max)
        assertTrue(s.minutes >= 10)
        assertEquals(s, TiltSession.parse(s.line()))
    }

    @Test fun tiltGuardIgnoresShortStretchesAndOtherApps() {
        val g = TiltGuard()
        val chosen = mapOf("a.trade" to "Trade")
        for (i in 0..30) assertFalse(g.feed(t0 + i * 10_000L, "b.chat", chosen, 130, 70).alert)
        g.feed(t0 + 400_000, "a.trade", chosen, 90, 70)
        g.feed(t0 + 410_000, "a.trade", chosen, 92, 70)
        assertNull(g.feed(t0 + 420_000, null, chosen, 92, 70).ended) // 10 s, 2 readings: not kept
        assertNull(g.flush())
    }

    @Test fun tiltUsualAndApps() {
        assertEquals(74 to "this hour, from your band's past days", TiltGuard.usual(73.6, 58))
        assertEquals(83 to "resting + 25 bpm (no hourly usual yet)", TiltGuard.usual(null, 58))
        assertNull(TiltGuard.usual(null, null))
        val apps = listOf(TiltApp("a.trade", "Trade | Pro"), TiltApp("b.x", "X=Y"), TiltApp("a.trade", "dup"))
        val back = TiltApps.parse(TiltApps.join(apps))
        assertEquals(listOf("a.trade", "b.x"), back.map { it.pkg })
        assertEquals("Trade   Pro", back[0].label)
        assertNull(TiltApps.join(emptyList()))
        assertTrue(TiltApps.parse(null).isEmpty())
    }
}
