package app.small.airlive

import android.hardware.Sensor
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.12 fork C: Q1 rep speed fade, Q2 push / pull / legs, Q3 benchmarks, Q5 circuit time, Q8 best hour; made-up numbers only. */
class StrengthTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val day0: LocalDate = LocalDate.of(2026, 12, 6) // a Sunday
    private val DAY = 86_400_000L
    private fun at(d: LocalDate, h: Int, m: Int = 0) = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L

    /** Rep moments (ms) from gaps, starting at [from]. */
    private fun moments(from: Long, gaps: List<Int>): List<Long> { var t = from; return gaps.map { t += it; t } }

    // ---------------------------------------------------------------- Q1

    @Test fun repGapsLeavePausesOutAndCountThem() {
        val (ts, pauses) = RepFade.times(listOf(1_000L, 3_000L, 5_200L, 25_000L, 27_100L), 0L)
        assertEquals(listOf(RepTime(1, 1_000), RepTime(2, 2_000), RepTime(3, 2_200), RepTime(5, 2_100)), ts)
        assertEquals(1, pauses)
        // with no start known, the first rep has no time
        val (ts2, p2) = RepFade.times(listOf(1_000L, 3_000L), null)
        assertEquals(listOf(RepTime(2, 2_000)), ts2)
        assertEquals(0, p2)
        // exactly 15 s is still a rep
        assertEquals(1, RepFade.times(listOf(15_000L), 0L).first.size)
    }

    @Test fun fadeNeedsSixRepTimes() {
        val five = RepFade.set("Push-ups", 5, moments(0, listOf(2_000, 2_000, 2_000, 2_600, 2_600)), 0L)
        assertNull(five.fade)
        assertFalse(five.enough)
        assertEquals(5, five.times.size)
        val six = RepFade.set("Push-ups", 6, moments(0, listOf(2_000, 2_000, 2_000, 2_600, 2_600, 2_600)), 0L)
        assertEquals(0.30, six.fade!!, 1e-9)
        assertEquals(2_000.0, six.first3!!, 1e-9)
        assertEquals(2_600.0, six.last3!!, 1e-9)
        assertTrue(six.close)
        assertEquals(6, six.mark)
        assertEquals("30 % slower", RepFade.words(six.fade!!))
    }

    @Test fun twelveRepsMarkWhereThreeInARowFirstReachTheLimit() {
        val gaps = listOf(2_000, 2_000, 2_000, 2_100, 2_200, 2_400, 2_600, 2_800, 3_000, 3_100, 3_200, 3_300)
        val f = RepFade.set("Squats", 12, moments(0, gaps), 0L)
        assertEquals(3_200.0, f.last3!!, 1e-9)
        assertEquals(0.6, f.fade!!, 1e-9)
        assertEquals(8, f.mark) // reps 6-8 average 2 600 ms = 1.3 x 2 000
        assertEquals("60 % slower", RepFade.words(f.fade!!))
        // under 30 %: no mark
        val easy = RepFade.set("Squats", 6, moments(0, listOf(2_000, 2_000, 2_000, 2_100, 2_200, 2_300)), 0L)
        assertFalse(easy.close)
        assertNull(easy.mark)
        assertEquals("5 % faster", RepFade.words(-0.05))
        assertEquals("the same speed", RepFade.words(0.001))
        assertEquals("2.1 s", RepFade.secs(2_100.0))
    }

    private val plan = Plan(listOf(Exercise("Push-ups", 15, Counting.NEAR), Exercise("Squats", 15, Counting.MOTION), Exercise("Plank", 45, Counting.SECONDS)))

    @Test fun liveSetIsTimedFromItsWorkStart() {
        val t0 = at(day0, 18)
        val reps = moments(t0, listOf(2_000, 2_000, 2_000, 2_400, 2_700, 2_800, 2_900))
        val l = CircuitLive(plan, 0, listOf(7, 0, 0), CircuitLive.Phase.WORK, 0, t0 - 30_000, repT = listOf(reps), workFrom = listOf(t0))
        val f = RepFade.live(l)!!
        assertEquals("Push-ups", f.name)
        assertEquals(7, f.times.size)
        assertEquals(2_000, f.times.first().ms)
        assertEquals((2_700 + 2_800 + 2_900) / 3.0 / 2_000 - 1, f.fade!!, 1e-9)
        assertTrue(f.close)
        // the timed move has no rep times
        val plank = RepFade.live(l.copy(index = 2))!!
        assertTrue(plank.timedMove)
        assertNull(plank.fade)
        // before the first exercise's start is known, the first rep has no time
        assertEquals(6, RepFade.live(l.copy(workFrom = emptyList()))!!.times.size)
    }

    private fun run(start: Long, gaps: List<List<Int>>, names: List<String> = listOf("Push-ups", "Squats", "Plank"), reps: List<Int> = listOf(15, 15, 45), restS: Int = 60): CircuitRun {
        var t = 0
        val work = ArrayList<Pair<Int, Int>>()
        val repT = ArrayList<List<Int>>()
        names.indices.forEach { k ->
            val from = t
            val g = gaps.getOrElse(k) { emptyList() }
            var x = from
            repT += g.map { x += it; x }
            val to = if (g.isEmpty()) from + reps[k] * 1_000 else x
            work += from to to
            t = to + restS * 1_000
        }
        return CircuitRun(start, start + t.toLong(), names, reps, reps, 70, 140, 25, repT, work)
    }

    private val even = List(15) { 2_000 }
    private fun fading(p: Int) = List(15) { i -> if (i < 3) 2_000 else 2_000 + 2_000 * p / 100 * (i - 2) / 12 }

    @Test fun finishedCircuitSetBySetAgainstItsUsual() {
        val now = at(day0, 18)
        val old = (1..5).map { k -> run(now - k * 3 * DAY, listOf(fading(20), even)) }
        val tooOld = run(now - 40 * DAY, listOf(fading(90), even))
        val last = run(now, listOf(fading(40), even))
        val sets = RepFade.run(last)
        assertEquals(listOf("Push-ups", "Squats", "Plank"), sets.map { it.name })
        assertTrue(sets[0].close)
        assertEquals(0.0, sets[1].fade!!, 1e-9)
        assertTrue(sets[2].timedMove)
        val u = RepFade.usual(old + tooOld + last, "Push-ups", last.start, zone)
        assertEquals(5, u.sets)
        assertEquals(RepFade.setOf(old[0], 0).fade!!, u.median!!, 1e-9)
        // a tagged day is left out and counted; under 3 sets no usual
        val tagged = RepFade.usual(old + last, "Push-ups", last.start, zone, setOf(LocalDate.ofInstant(java.time.Instant.ofEpochMilli(old[0].start), zone)))
        assertEquals(4, tagged.sets)
        assertEquals(1, tagged.tagged)
        assertNull(RepFade.usual(old.take(2) + last, "Push-ups", last.start, zone).median)
        // the circuit's mean rep time (Q8)
        assertEquals((fading(40) + even).average(), RepFade.meanRep(last)!!, 1e-9)
    }

    @Test fun circuitsKeptBefore412HaveNoRepTimes() {
        val r = CircuitRun(at(day0, 9), at(day0, 9, 9), listOf("Push-ups", "Squats"), listOf(15, 15), listOf(15, 15), 70, 130, 22)
        assertFalse(RepFade.hasTimes(r))
        assertTrue(RepFade.run(r).all { it.fade == null && it.times.isEmpty() })
        assertNull(RepFade.meanRep(r))
    }

    // ---------------------------------------------------------------- Q2

    @Test fun eachExerciseSitsInOneGroup() {
        assertEquals(MoveGroup.PUSH, PushPull.group("Push-ups"))
        assertEquals(MoveGroup.PUSH, PushPull.group("Knee push-ups"))
        assertEquals(MoveGroup.PUSH, PushPull.group("Dips"))
        assertEquals(MoveGroup.PULL, PushPull.group("Pull-ups"))
        assertEquals(MoveGroup.PULL, PushPull.group("Assisted pull-ups"))
        assertEquals(MoveGroup.LEGS, PushPull.group("Lunges"))
        assertEquals(MoveGroup.LEGS, PushPull.group("Jump squats"))
        assertEquals(MoveGroup.WHOLE, PushPull.group("Burpees"))
        assertEquals(MoveGroup.WHOLE, PushPull.group("Skips"))
        assertEquals(MoveGroup.CORE, PushPull.group("Plank"))
        assertEquals(MoveGroup.OTHER, PushPull.group("Made-up move"))
        // every catalogue move has a group other than "other"
        assertTrue(Moves.CATALOG.none { PushPull.group(it.name) == MoveGroup.OTHER })
    }

    private fun simple(d: LocalDate, h: Int, names: List<String>, reps: List<Int>) = CircuitRun(at(d, h), at(d, h, 9), names, reps, reps, 70, 130, 22)

    @Test fun weeksStartOnMondayAndThePlankSitsApart() {
        assertEquals(LocalDate.of(2026, 11, 30), PushPull.monday(day0))
        assertEquals(LocalDate.of(2026, 11, 30), PushPull.monday(LocalDate.of(2026, 11, 30)))
        val runs = listOf(
            simple(LocalDate.of(2026, 11, 29), 9, listOf("Push-ups", "Pull-ups"), listOf(20, 10)), // the Sunday before
            simple(LocalDate.of(2026, 11, 30), 9, listOf("Push-ups", "Pull-ups", "Plank"), listOf(30, 10, 45)),
            simple(day0, 9, listOf("Push-ups", "Squats", "Pull-ups"), listOf(30, 20, 20)),
        )
        val w = PushPull.week(runs, LocalDate.of(2026, 11, 30), zone)
        assertEquals(60, w.of(MoveGroup.PUSH))
        assertEquals(30, w.of(MoveGroup.PULL))
        assertEquals(20, w.of(MoveGroup.LEGS))
        assertEquals(0, w.of(MoveGroup.CORE))
        assertEquals(45, w.plankS)
        assertEquals(2, w.circuits)
        assertEquals(2.0, w.ratio!!, 1e-9)
        assertEquals("2.0 to 1", PushPull.ratioWords(w.ratio))
        // up to a day shown: only the days up to it
        assertEquals(30, PushPull.week(runs, LocalDate.of(2026, 11, 30), zone, upTo = LocalDate.of(2026, 12, 2)).of(MoveGroup.PUSH))
    }

    @Test fun ratioAgainstTheFourWeeksBefore() {
        val m = PushPull.monday(day0)
        val runs = (1..4).map { k -> simple(m.minusWeeks(k.toLong()).plusDays(2), 9, listOf("Push-ups", "Pull-ups"), listOf(30, 30 - k * 5)) } +
            simple(day0, 9, listOf("Push-ups", "Pull-ups"), listOf(45, 15))
        val v = PushPull.view(runs, day0, zone)
        assertEquals(3.0, v.week.ratio!!, 1e-9)
        assertEquals(4, v.before.size)
        assertEquals(m.minusWeeks(1), v.before.first().from)
        // ratios 30/25 1.2, 30/20 1.5, 30/15 2.0, 30/10 3.0: median 1.75
        assertEquals(1.75, v.usualRatio!!, 1e-9)
        assertEquals(4, v.ratioWeeks)
        // a tagged day in a week before is left out and counted
        val tag = m.minusWeeks(1).plusDays(2)
        val vt = PushPull.view(runs, day0, zone, setOf(tag))
        assertEquals(1, vt.before.first().tagged)
        assertEquals(0, vt.before.first().circuits)
        assertEquals(3, vt.ratioWeeks)
        // one week with both: no usual yet
        assertNull(PushPull.view(listOf(runs.first(), runs.last()), day0, zone).usualRatio)
    }

    @Test fun aSideIsSkippedOnlyAtZeroAgainstThirty() {
        fun w(push: Int, pull: Int) = WeekReps(day0, mapOf(MoveGroup.PUSH to push, MoveGroup.PULL to pull), 0, 1)
        assertEquals(MoveGroup.PULL, PushPull.skipped(w(30, 0)))
        assertNull(PushPull.skipped(w(29, 0)))
        assertEquals(MoveGroup.PUSH, PushPull.skipped(w(0, 30)))
        assertNull(PushPull.skipped(w(0, 0)))
        assertNull(PushPull.skipped(w(80, 2)))
        assertNull(w(30, 0).ratio)
        assertEquals("no pull reps", PushPull.ratioWords(null))
    }

    // ---------------------------------------------------------------- Q5

    @Test fun spansGiveWorkRestAndRepsAMinute() {
        val r = CircuitRun(0L, 600_000L, listOf("Push-ups", "Squats", "Plank"), listOf(15, 15, 45), listOf(15, 15, 45), 70, 140, 25,
            work = listOf(0 to 60_000, 120_000 to 200_000, 260_000 to 305_000))
        val ct = CircuitTimes.of(r)
        assertTrue(ct.spans)
        assertEquals(600_000L, ct.totalMs)
        assertEquals(185_000L, ct.workMs)
        assertEquals(120_000L, ct.restMs)
        assertEquals(30, ct.reps)
        assertEquals(140_000L, ct.countedWorkMs)
        assertEquals(30 / (140_000 / 60_000.0), ct.repsPerMin!!, 1e-9)
        assertEquals(listOf("Plank"), ct.timedMoves)
        assertEquals("10 min", CircuitTimes.dur(ct.totalMs))
        assertEquals("3 min 5 s", CircuitTimes.dur(ct.workMs!!))
        assertEquals("45 s", CircuitTimes.dur(45_000))
    }

    @Test fun olderRunsHaveOnlyTheirTotal() {
        val r = CircuitRun(0L, 540_000L, listOf("Push-ups", "Squats"), listOf(15, 15), listOf(15, 15), 70, 140, 25)
        val ct = CircuitTimes.of(r)
        assertFalse(ct.spans)
        assertEquals(540_000L, ct.totalMs)
        assertNull(ct.workMs)
        assertNull(ct.restMs)
        assertNull(ct.repsPerMin)
        assertEquals(30, ct.reps)
    }

    @Test fun sameRepsFasterThanWeeksAgo() {
        val names = listOf("Push-ups", "Squats")
        fun r(d: LocalDate, totalS: Int, reps: Int = 15) = CircuitRun(at(d, 18), at(d, 18) + totalS * 1_000L, names, listOf(reps, reps), listOf(15, 15), 70, 140, 25)
        val latest = r(day0, 550)
        val runs = listOf(r(day0.minusDays(35), 640), r(day0.minusDays(28), 620), r(day0.minusDays(20), 600), latest)
        val p = CircuitTimes.progress(runs, latest, zone)!!
        assertEquals(28, p.days)
        assertEquals(70_000L, p.fasterMs)
        assertEquals("Same reps, 1 min 10 s faster than 4 weeks ago", CircuitTimes.line(p))
        // a tagged day is skipped: the run before it is used
        val p2 = CircuitTimes.progress(runs, latest, zone, setOf(day0.minusDays(28)))!!
        assertEquals(35, p2.days)
        // nothing 21 days before: no line
        assertNull(CircuitTimes.progress(listOf(r(day0.minusDays(20), 600), latest), latest, zone))
        // other reps and about the same time
        val q = CircuitTimes.progress(listOf(r(day0.minusDays(21), 553, 12), latest), latest, zone)!!
        assertEquals("30 reps against 24, in about the same time as 3 weeks ago", CircuitTimes.line(q))
        // the last 8 of one circuit, oldest first
        val many = (0 until 11).map { r(day0.minusDays(20L - it), 600 - it) } + r(day0, 500).copy(names = listOf("Push-ups", "Lunges"))
        val same = CircuitTimes.same(many, latest.key)
        assertEquals(8, same.size)
        assertTrue(same.zipWithNext().all { (a, b) -> a.start < b.start })
    }

    // ---------------------------------------------------------------- Q8

    @Test fun twoHourSlots() {
        assertEquals(6, TrainHour.slotOf(at(day0, 7, 30), zone))
        assertEquals(18, TrainHour.slotOf(at(day0, 19, 59), zone))
        assertEquals("22:00 to 00:00", TrainHour.slotWords(22))
        assertEquals("between 06:00 and 08:00", TrainHour.between(6))
    }

    @Test fun beatsUsedFromTheBandsMinutes() {
        val d0 = at(day0, 0)
        val hr = IntArray(1440) { if (it in 600..609) 120 else 0 }
        // 10:00 to 10:10, every minute read: 1 200 beats
        assertEquals(1_200.0, TrainHour.beatsUsed(at(day0, 10), at(day0, 10, 10), hr, d0)!!, 1e-6)
        // half a minute either side: 9 of 10 minutes read (90 %), filled at the read rate
        assertEquals(1_200.0, TrainHour.beatsUsed(at(day0, 10) + 30_000, at(day0, 10, 10) + 30_000, hr, d0)!!, 1e-6)
        // under 80 % read: none
        assertNull(TrainHour.beatsUsed(at(day0, 10, 5), at(day0, 10, 15), hr, d0))
        assertNull(TrainHour.beatsUsed(at(day0, 10), at(day0, 10), hr, d0))
        // a span past the day's minutes reads nothing there
        assertNull(TrainHour.beatsUsed(at(day0, 23, 55), at(day0, 23, 55) + 20 * 60_000L, IntArray(1440) { 100 }, d0))
    }

    private fun session(d: LocalDate, h: Int, key: String, beats: Double) = HourSession(at(d, h), true, key, beats, beats / 6, 150, 30, null, 2_100.0)

    @Test fun aSlotShowsFromFiveSessions() {
        val now = at(day0, 20)
        val s = (1..4).map { session(day0.minusDays(it.toLong()), 7, "A", 1_000.0) } + (1..5).map { session(day0.minusDays(it.toLong()), 18, "B", 900.0) }
        val v = TrainHour.view(s, zone, now)
        assertEquals(listOf(6, 18), v.circuits.map { it.fromH })
        assertFalse(v.circuits[0].shown)
        assertTrue(v.circuits[1].shown)
        assertEquals(150.0, v.circuits[1].peak!!, 1e-9)
        assertEquals(30.0, v.circuits[1].drop!!, 1e-9)
        assertEquals(150.0, v.circuits[1].perMin!!, 1e-9)
        // two different circuits: no same-circuit line
        assertNull(v.same)
        // older than 90 days and tagged days are left out (tagged counted)
        val old = session(day0.minusDays(100), 7, "A", 1_000.0)
        val tagged = session(day0.minusDays(10), 7, "A", 1_000.0)
        val v2 = TrainHour.view(s + old + tagged, zone, now, setOf(day0.minusDays(10)))
        assertEquals(1, v2.tagged)
        assertEquals(4, v2.circuits[0].n)
    }

    @Test fun theSameCircuitInTwoSlotsEachWithFiveRuns() {
        val now = at(day0, 20)
        val morning = (1..5).map { session(day0.minusDays(it.toLong()), 7, "Pull-ups+Push-ups+Squats", 1_000.0 + it) }
        val evening = (1..5).map { session(day0.minusDays(it.toLong()), 18, "Pull-ups+Push-ups+Squats", 940.0 + it) }
        val v = TrainHour.view(morning + evening, zone, now)
        val sm = v.same!!
        assertEquals(18, sm.lowH)
        assertEquals(6, sm.highH)
        assertEquals(943.0, sm.low, 1e-9)
        assertEquals(1_003.0, sm.high, 1e-9)
        assertEquals("Between 18:00 and 20:00 the same circuit costs 6 % fewer beats than between 06:00 and 08:00", TrainHour.line(sm))
        // four runs in one slot: not yet
        assertNull(TrainHour.view(morning + evening.drop(1), zone, now).same)
        assertEquals("Pull-ups, push-ups, squats", TrainHour.keyWords(sm.key))
    }

    @Test fun circuitsAndWorkoutsBecomeSessions() {
        val r = CircuitRun(at(day0, 7), at(day0, 7, 10), listOf("Push-ups", "Squats"), listOf(15, 15), listOf(15, 15), 70, 150, 31,
            listOf(List(15) { (it + 1) * 2_000 }, List(15) { 120_000 + (it + 1) * 2_000 }), listOf(0 to 30_000, 120_000 to 150_000))
        val c = TrainHour.circuit(r, 1_100.0)
        assertTrue(c.circuit)
        assertEquals(1_100.0 / 10.0, c.perMin!!, 1e-9) // 10 minutes start to end: the circuit's average bpm
        assertEquals(150, c.peak)
        assertEquals(31, c.drop1)
        assertEquals(2_000.0, c.repMs!!, 1e-9)
        val w = Workout("RUNNING", null, java.time.Instant.ofEpochMilli(at(day0, 18)), java.time.Instant.ofEpochMilli(at(day0, 18, 40)), 140, 171)
        val ws = TrainHour.workout(WorkoutIns(w, null, 38, 92))
        assertFalse(ws.circuit)
        assertEquals(140.0, ws.perMin!!, 1e-9)
        assertEquals(171, ws.peak)
        assertEquals(38, ws.drop2)
        assertEquals(92, ws.load)
        val v = TrainHour.view(TrainHour.sessions(listOf(r), mapOf(r.start to 1_100.0), listOf(WorkoutIns(w, null, 38, 92))), zone, at(day0, 20))
        assertEquals(1, v.nCircuits)
        assertEquals(1, v.nWorkouts)
        assertEquals(listOf(18), v.workouts.map { it.fromH })
    }

    @Test fun beatsFileRoundTrip() {
        val lines = Strength.beatsLines(mapOf(5L to 812.25, 2L to 640.0), setOf(9L))
        assertEquals(listOf("2,640.0", "5,812.3", "9,thin"), lines)
        val (b, thin) = Strength.parseBeats(lines + listOf("bad", "x,1", "7,-3", ""))
        assertEquals(mapOf(2L to 640.0, 5L to 812.3), b)
        assertEquals(setOf(9L), thin)
    }

    // ---------------------------------------------------------------- Q3

    private class Clock0(var t: Long)

    private fun env(c: Clock0, types: Set<Int> = emptySet()) = LabEnv(now = { c.t }, ui = { UiState(lab = LabUi(sensorTypes = types)) })

    @Test fun pushUpsAreCountedCheckedAndKeptWithThePeak() {
        val c = Clock0(at(day0, 8))
        val t0 = c.t
        val test = StrengthTests.create(StrengthTests.BENCH, env(c), "pushups") as BenchTest
        assertEquals(Bench.PUSHUPS, test.bench)
        assertEquals(Sensor.TYPE_PROXIMITY, test.sensors.single())
        test.start(t0)
        c.t += 1_000; test.onTick(c.t)
        assertEquals(BenchPhase.READY, test.view().phase)
        assertEquals(4, test.view().readyLeft)
        test.onBpm(c.t, 150, emptyList()) // before Go: not the peak
        c.t = t0 + 5_000; test.onTick(c.t)
        assertEquals(BenchPhase.COUNT, test.view().phase)
        repeat(3) {
            c.t += 300; test.onSensor(Sensor.TYPE_PROXIMITY, 0, floatArrayOf(0f))
            c.t += 400; test.onSensor(Sensor.TYPE_PROXIMITY, 0, floatArrayOf(5f))
            c.t += 100; test.onTick(c.t)
        }
        test.onBpm(c.t, 131, emptyList())
        assertEquals(3, test.view().counted)
        test.act("plus") // one the sensor missed
        assertEquals(4, test.view().value)
        test.act("done")
        assertEquals(BenchPhase.CHECK, test.view().phase)
        c.t += 10_000; test.onBpm(c.t, 138, emptyList())  // within 15 s of the end: the peak
        c.t += 10_000; test.onBpm(c.t, 160, emptyList())  // later: not
        test.act("plus"); test.act("minus"); test.act("plus")
        assertEquals(5, test.view().value)
        test.stop(c.t)
        assertTrue(test.done)
        assertTrue(test.view().kept)
        val r = test.results().single()
        assertEquals(t0, r.t)
        assertEquals("lab.benchPushups", r.key)
        assertEquals(5.0, r.value, 1e-9)
        assertEquals("peak 138 bpm; counted 3 reps, kept as 5", r.extra)
        assertEquals(138, Benchmarks.peakOf(r.extra))
    }

    @Test fun aHoldIsClockedAndCorrectedInFives() {
        val c = Clock0(at(day0, 8))
        val test = StrengthTests.create(StrengthTests.BENCH, env(c), "plank") as BenchTest
        assertEquals(0, test.sensors.size)
        test.start(c.t)
        c.t += 5_000; test.onTick(c.t)
        c.t += 47_400; test.onTick(c.t)
        assertEquals(47, test.view().value)
        test.act("plus") // no fixing a running clock
        test.act("done")
        assertEquals(BenchPhase.CHECK, test.view().phase)
        assertEquals(47, test.view().counted)
        test.act("minus5")
        test.stop(c.t)
        val r = test.results().single()
        assertEquals(42.0, r.value, 1e-9)
        assertEquals("no peak: no band reading; counted 47 s, kept as 42", r.extra)
        assertNull(Benchmarks.peakOf(r.extra))
    }

    @Test fun sitToStandsEndAtThirtySeconds() {
        val c = Clock0(at(day0, 8))
        val test = StrengthTests.create(StrengthTests.BENCH, env(c), "sitstand") as BenchTest
        assertEquals(Sensor.TYPE_ACCELEROMETER, test.sensors.single())
        assertTrue(test.keepAlive)
        test.start(c.t)
        c.t += 5_000; test.onTick(c.t)
        c.t += 12_000; test.onTick(c.t)
        assertEquals(18, test.view().left)
        repeat(14) { test.act("plus") }
        c.t += 18_500; test.onTick(c.t)
        val v = test.view()
        assertEquals(BenchPhase.CHECK, v.phase)
        assertEquals(0, v.left)
        assertEquals(14, v.value)
        // round 7 C-166: the screen's Keep is the check, then the end (a pocket bench keeps no unchecked count)
        test.act("keep")
        test.stop(c.t)
        assertEquals(14.0, test.results().single().value, 1e-9)
    }

    @Test fun nothingIsKeptBeforeGoOrWhenLeftOut() {
        val c = Clock0(at(day0, 8))
        val early = StrengthTests.create(StrengthTests.BENCH, env(c), "hang") as BenchTest
        early.start(c.t)
        c.t += 2_000; early.stop(c.t)
        assertTrue(early.view().discarded)
        assertTrue(early.results().isEmpty())
        val out = StrengthTests.create(StrengthTests.BENCH, env(c), "wallsit") as BenchTest
        out.start(c.t)
        c.t += 30_000; out.onTick(c.t)
        out.act("done"); out.act("discard"); out.stop(c.t)
        assertTrue(out.results().isEmpty())
        // a phone without the sensor: counted by taps
        val taps = StrengthTests.create(StrengthTests.BENCH, env(c, setOf(Sensor.TYPE_ACCELEROMETER)), "pushups") as BenchTest
        assertEquals(0, taps.sensors.size)
        assertFalse(taps.view().sensor)
        assertNull(StrengthTests.create("other", env(c), ""))
    }

    @Test fun dueDaysTrendAndBestOfTheDay() {
        assertEquals(LocalDate.of(2026, 12, 1), Benchmarks.due(LocalDate.of(2026, 11, 1)))
        val k = Bench.PUSHUPS.key
        val rs = (0 until 4).map { LabResult(at(day0.minusDays(90L - it * 30), 8), k, 20.0 + it * 3, "peak 150 bpm") }
        val t = Benchmarks.trend(rs, Bench.PUSHUPS)
        assertEquals(4, t.pts.size)
        assertEquals(3.0, t.perMonth!!, 1e-6)
        assertEquals(29.0, t.best!!.value, 1e-9)
        assertNull(Benchmarks.trend(rs.take(2), Bench.PUSHUPS).perMonth)
        assertEquals(rs.last(), Benchmarks.last(rs, Bench.PUSHUPS))
        assertNull(Benchmarks.last(rs, Bench.PLANK))
        assertEquals(12, Benchmarks.trend((0 until 15).map { LabResult(it * DAY, k, it.toDouble()) }, Bench.PUSHUPS).pts.size)
        // two tries on a day: the day keeps the best
        val day = LabMetrics.byDay(listOf(LabResult(at(day0, 8), k, 20.0), LabResult(at(day0, 8, 20), k, 23.0), LabResult(at(day0, 8, 40), k, 21.0)), zone)
        assertEquals(23.0, day.getValue(day0).getValue(k), 1e-9)
        assertEquals("23 reps", Benchmarks.value(Bench.PUSHUPS, 23.0))
    }

    @Test fun benchmarksJoinTheCheckUpDay() {
        val steps = Benchmarks.CHECKUP
        assertEquals(listOf("bench.pushups", "bench.pullups", "bench.plank", "bench.hang", "bench.wallsit", "bench.sitstand"), steps.map { it.id })
        assertEquals(14, steps.sumOf { it.mins })
        assertEquals(Benchmarks.minutes, steps.sumOf { it.mins })
        for (s in steps) {
            assertTrue(s.route, s.route.removePrefix("test:") in StrengthTests.IDS)
            assertEquals(s.id, Benchmarks.fromRoute(s.route.removePrefix("test:"))?.let { "bench.${it.id}" })
            assertTrue(s.key, s.key in StrengthMetrics.BEST_HIGH)
            assertNotNull(s.key, LabMetrics.all.firstOrNull { it.key == s.key })
        }
        assertNull(Benchmarks.fromRoute("bench"))
        // the step is done by its result that day
        val plank = steps.first { it.id == "bench.plank" }
        val lab = listOf(LabResult(at(day0, 8, 10), Bench.PLANK.key, 95.0, "peak 120 bpm"), LabResult(at(day0.minusDays(1), 8), Bench.PLANK.key, 80.0))
        assertEquals(95.0, Checks.stepValue(plank, day0, zone, lab, emptyList(), emptyList())!!, 1e-9)
        assertNull(Checks.stepValue(plank, day0.minusDays(2), zone, lab, emptyList(), emptyList()))
        // the one routine kind, run without the band
        assertEquals(listOf(StrengthTests.BENCH), StrengthTests.KINDS.map { it.id })
        assertTrue(StrengthTests.BAND.isEmpty())
        assertTrue(StrengthTests.KINDS.single().takes.contains("14 minutes"))
    }
}
