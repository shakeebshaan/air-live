package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.sin

/*
 * 4.9 fork B: P15 wind-down exercises, P16 wake missions, P18 wake proof. Made-up heart traces, motion traces and times
 * only. Tests start at t = 0 on purpose (no "time 0 = not started" sentinel may hide in the logic).
 */
class BedsideTest {
    private class Clock { var t = 0L }

    private fun band(rest: Int?) = BandDay(source = "org.example.band", excluded = emptyMap(), restingHr = rest, readAt = Instant.EPOCH)

    @Before fun place() = PhonePlace.reset()

    // ---------------------------------------------------------------- P15 wind-down: the end rule

    /** Minutes at 70, then at [low] from minute [drop] (a reading a second, a tick a second) until done or [until]. */
    private fun wind(way: WindWay = WindWay.BREATH, voice: Boolean = false, rest: Int? = 58, drop: Int = 10, low: Int = 55, until: Int = 120, stopAt: Int? = null, said: MutableList<Pair<Long, String>> = mutableListOf()): WindDownTest {
        val c = Clock()
        val env = LabEnv(ui = { UiState(history = band(rest)) }, now = { c.t }, say = { said += c.t to it })
        val t = WindDownTest(env, WindDown.arg(way, voice))
        t.start(0)
        var s = 0
        while (!t.done && s < until * 60) {
            c.t = s * 1000L
            t.onBpm(c.t, if (s / 60 < drop) 70 else low, emptyList())
            t.onTick(c.t)
            if (stopAt != null && s == stopAt * 60) t.stop(c.t)
            s++
        }
        return t
    }

    @Test fun windDownEndsWhenTheHeartSettlesAndKeepsTheWay() {
        val said = mutableListOf<Pair<Long, String>>()
        val t = wind(voice = true, said = said)
        assertTrue(t.done)
        val v = t.view()
        // as the fall-asleep timer: the 5-minute average first reaches 58 at minute 14, then holds 10 minutes
        assertEquals(14, v.settled)
        assertTrue(v.confirmed)
        assertEquals(14, v.quietAt)
        assertNull(v.cue)
        assertNull(v.why)
        val r = t.results().single()
        assertEquals(WindDown.KEY, r.key)
        assertEquals(14.0, r.value, 1e-9)
        assertEquals(WindWay.BREATH, WindDown.wayOf(r))
        assertFalse(r.extra.contains(","))
        // the voice went quiet at the settle's first minute: nothing said after minute 14 began counting
        assertTrue(said.isNotEmpty())
        assertTrue("last cue at ${said.last().first}", said.last().first <= 14 * 60_000L + 1000)
    }

    @Test fun windDownNeedsTheSleepingLevel() {
        val t = wind(rest = null)
        assertTrue(t.done)
        assertTrue(t.view().why!!.contains("resting heart rate"))
        assertNull(t.view().cue)
        assertTrue(t.results().isEmpty())
    }

    @Test fun windDownStopsAtNinetyMinutesAndKeepsNothingUnsettled() {
        val never = wind(low = 64)
        assertTrue(never.done)
        assertNull(never.view().settled)
        assertTrue(never.view().why!!.contains("${WindDown.MAX_MIN} minutes"))
        assertTrue(never.results().isEmpty())
        val stopped = wind(stopAt = 16)
        assertTrue(stopped.done)
        assertFalse(stopped.view().confirmed)
        assertTrue(stopped.results().isEmpty())
    }

    // ---------------------------------------------------------------- P15: the timings

    @Test fun breathingPacesFourSevenEight() {
        assertEquals(19_000L, WindDown.CYCLE_MS)
        val a = WindDown.cue(WindWay.BREATH, 0, 1)
        assertEquals(BreathPhase.IN, a.phase); assertEquals(0L, a.fromMs); assertEquals(4000L, a.lenMs)
        assertEquals("4 s · breath 1", a.sub)
        assertEquals("1 s · breath 1", WindDown.cue(WindWay.BREATH, 3_999, 1).sub)
        val h = WindDown.cue(WindWay.BREATH, 4_000, 1)
        assertEquals(BreathPhase.HOLD, h.phase); assertEquals(4_000L, h.fromMs); assertEquals(7_000L, h.lenMs)
        assertEquals(BreathPhase.HOLD, WindDown.cue(WindWay.BREATH, 10_999, 1).phase)
        val o = WindDown.cue(WindWay.BREATH, 11_000, 1)
        assertEquals(BreathPhase.OUT, o.phase); assertEquals(11_000L, o.fromMs); assertEquals(8_000L, o.lenMs)
        assertEquals(BreathPhase.OUT, WindDown.cue(WindWay.BREATH, 18_999, 1).phase)
        val b2 = WindDown.cue(WindWay.BREATH, 19_000, 1)
        assertEquals(BreathPhase.IN, b2.phase); assertEquals(3, b2.index); assertEquals(19_000L, b2.fromMs)
        assertEquals("4 s · breath 2", b2.sub)
    }

    @Test fun wordsEveryTenSecondsAndScanEveryTwenty() {
        assertEquals(0, WindDown.cue(WindWay.WORDS, 9_999, 3).index)
        assertEquals(1, WindDown.cue(WindWay.WORDS, 10_000, 3).index)
        assertEquals(10_000L, WindDown.cue(WindWay.WORDS, 10_000, 3).fromMs)
        assertEquals("Your toes", WindDown.cue(WindWay.SCAN, 0, 3).text)
        assertEquals(WindDown.PARTS[1], WindDown.cue(WindWay.SCAN, 20_000, 3).text)
        assertEquals(WindDown.PARTS.last(), WindDown.cue(WindWay.SCAN, (WindDown.PARTS.size - 1) * 20_000L, 3).text)
        // from the toes up, then again
        assertEquals("Your toes", WindDown.cue(WindWay.SCAN, WindDown.PARTS.size * 20_000L, 3).text)
        assertEquals(20_000L, WindDown.cue(WindWay.SCAN, 0, 3).lenMs)
    }

    @Test fun noWordComesBackWithinThirty() {
        assertEquals(WindDown.WORDS.size, WindDown.WORDS.toSet().size)
        for (seed in listOf(0L, 7L, 1_234_567L)) {
            // 90 minutes is 540 words: over four passes through the list
            val w = (0 until 600).map { WindDown.wordAt(it, seed) }
            assertEquals(WindDown.WORDS.toSet(), w.take(WindDown.WORDS.size).toSet())
            for (i in 0 until w.size - WindDown.NO_REPEAT) {
                val win = w.subList(i, i + WindDown.NO_REPEAT + 1)
                assertEquals("seed $seed at $i", win.size, win.toSet().size)
            }
        }
        // another run, another order
        assertFalse((0 until 20).map { WindDown.wordAt(it, 1) } == (0 until 20).map { WindDown.wordAt(it, 2) })
    }

    @Test fun theVoiceCallsTheFirstEightBreathsThenRests() {
        fun at(ms: Long) = WindDown.spoken(WindWay.BREATH, WindDown.cue(WindWay.BREATH, ms, 1))
        assertEquals("In", at(0))
        assertEquals("Hold", at(4_000))
        assertEquals("Out", at(11_000))
        assertEquals("Out", at(7 * 19_000L + 11_000))
        assertEquals("Keep this rhythm, or breathe as you like", at(8 * 19_000L))
        assertNull(at(8 * 19_000L + 4_000))
        assertNull(at(20 * 19_000L))
        val c = WindDown.cue(WindWay.SCAN, 40_000, 1)
        assertEquals(c.text, WindDown.spoken(WindWay.SCAN, c))
    }

    @Test fun theVoiceSpeaksEachCueOnceOnlyWhenChosen() {
        val said = mutableListOf<Pair<Long, String>>()
        wind(way = WindWay.SCAN, voice = true, drop = 200, until = 1, said = said)
        assertEquals(listOf(0L to "Your toes", 20_000L to WindDown.PARTS[1], 40_000L to WindDown.PARTS[2]), said)
        val quiet = mutableListOf<Pair<Long, String>>()
        wind(way = WindWay.SCAN, voice = false, drop = 200, until = 1, said = quiet)
        assertTrue(quiet.isEmpty())
        assertEquals("scan;voice", WindDown.arg(WindWay.SCAN, true))
        assertEquals("478", WindDown.arg(WindWay.BREATH, false))
        assertEquals(WindWay.WORDS, WindWay.of("nonsense"))
    }

    // ---------------------------------------------------------------- P15: the per-way usual

    private fun res(way: WindWay, min: Double, t: Long = 0) = LabResult(t, WindDown.KEY, min, "${way.label}; sleeping level 58 bpm")

    @Test fun aWayNeedsThreeRunsForItsUsual() {
        val two = listOf(res(WindWay.WORDS, 10.0), res(WindWay.WORDS, 12.0), LabResult(0, AsleepTest.KEY, 5.0, ""))
        val s = WindDown.byWay(two)
        assertEquals(listOf(WindWay.WORDS, WindWay.SCAN, WindWay.BREATH), s.map { it.way })
        assertEquals(2, s[0].n)
        assertNull(s[0].median)
        assertNull(WindDown.fastestLine(s))
        val breath = two + listOf(res(WindWay.BREATH, 14.0), res(WindWay.BREATH, 8.0), res(WindWay.BREATH, 11.0))
        val s2 = WindDown.byWay(breath)
        assertEquals(11.0, s2[2].median!!, 1e-9)
        assertTrue(WindDown.fastestLine(s2)!!.startsWith("Your usual with 4-7-8 breathing"))
        val both = WindDown.byWay(breath + res(WindWay.WORDS, 20.0))
        assertEquals(12.0, both[0].median!!, 1e-9)
        val line = WindDown.fastestLine(both)!!
        assertTrue(line, line.startsWith("4-7-8 breathing settles you fastest"))
        assertTrue(line, line.contains("over 3 runs"))
    }

    // ---------------------------------------------------------------- P16 wake missions

    @Test fun stepsMissionCountsToTwentyThenStops() {
        val r = MissionRun(Mission.STEPS, 0)
        assertFalse(r.canStop(0))
        assertFalse(r.ui(0).canStop)
        repeat(19) { assertFalse(r.step(1000L + it)) }
        assertEquals(19, r.count)
        assertFalse(r.canStop(5_000))
        assertTrue(r.step(30_000))
        assertTrue(r.canStop(30_000))
        assertEquals("done", r.how(30_000))
        assertFalse(r.step(31_000))
        assertEquals(20, r.count)
        val u = r.ui(31_000)
        assertTrue(u.done); assertTrue(u.canStop)
        assertEquals("20 of 20 steps", Missions.progress(u))
        assertNull(Missions.stopNote(u))
        // a step mission ignores the motion sensor
        assertFalse(MissionRun(Mission.STEPS, 0).accel(0, 1.3f))
    }

    @Test fun squatsCountFromAMotionTrace() {
        val r = MissionRun(Mission.SQUATS, 0)
        assertFalse(r.step(10))
        var doneAt: Long? = null
        // 2-second squats, 0.35 g up and down, 50 samples a second, for up to 40 seconds
        for (k in 0..(40 * 50)) {
            val t = k * 20L
            if (r.accel(t, 1f + 0.35f * sin(2 * PI * t / 2000.0).toFloat())) { doneAt = t; break }
        }
        assertNotNull(doneAt)
        assertEquals(10, r.count)
        assertTrue("done at $doneAt", doneAt!! in 18_000L..24_000L)
        assertTrue(r.canStop(doneAt))
        assertEquals("done", r.how(doneAt))
        // a phone lying still counts nothing
        val still = MissionRun(Mission.SQUATS, 0)
        for (k in 0..(30 * 50)) still.accel(k * 20L, 1f)
        assertEquals(0, still.count)
        assertFalse(still.canStop(30_000))
    }

    @Test fun aPlainStopComesBackAfterTenMinutes() {
        val ring = 5_000L
        val r = MissionRun(Mission.STEPS, ring)
        repeat(4) { r.step(ring + it) }
        val ten = ring + MissionRun.PLAIN_STOP_MS
        assertFalse(r.canStop(ten - 1))
        assertFalse(r.ui(ten - 1).plainStop)
        assertTrue(r.canStop(ten))
        val u = r.ui(ten)
        assertTrue(u.plainStop); assertTrue(u.canStop)
        assertEquals(ten, u.plainAt)
        assertEquals("plain", r.how(ten))
        assertEquals("4 of 20 steps after 10 minutes of ringing: Stop is back.", Missions.stopNote(u))
    }

    @Test fun eachRingStartsItsOwnMission() {
        // a snooze drops the run; the next ring starts a new one from nothing, with its own 10 minutes
        val first = MissionRun(Mission.STEPS, 0)
        repeat(12) { first.step(it.toLong()) }
        val next = MissionRun(Mission.STEPS, 9 * 60_000L)
        assertEquals(0, next.count)
        assertEquals(9 * 60_000L + MissionRun.PLAIN_STOP_MS, next.ui(9 * 60_000L).plainAt)
        assertFalse(next.canStop(MissionRun.PLAIN_STOP_MS))
    }

    @Test fun noSensorOrNoPermissionFallsBackToATap() {
        assertTrue(Missions.fallback(Mission.STEPS, false, true, true)!!.contains("no step detector"))
        assertTrue(Missions.fallback(Mission.STEPS, true, false, true)!!.contains("not allowed"))
        assertNull(Missions.fallback(Mission.STEPS, true, true, false))
        assertTrue(Missions.fallback(Mission.SQUATS, true, true, false)!!.contains("no motion sensor"))
        assertNull(Missions.fallback(Mission.SQUATS, false, false, true))
        assertNull(Missions.fallback(Mission.TAP, false, false, false))
        val fb = Missions.fallback(Mission.STEPS, false, true, true)
        val r = MissionRun(Mission.STEPS, 0, fb)
        assertTrue(r.canStop(0))
        assertFalse(r.step(1))
        assertEquals("tap", r.how(1))
        assertEquals(fb, Missions.stopNote(r.ui(1)))
        val tap = MissionRun(Mission.TAP, 0)
        assertTrue(tap.canStop(0))
        assertEquals("tap", tap.how(0))
        assertNull(Missions.stopNote(tap.ui(0)))
        assertEquals(Mission.TAP, Mission.of(null))
        assertEquals(Mission.SQUATS, Mission.of("squats"))
    }

    @Test fun theMissionLogRoundTrips() {
        val a = MissionLog(2_000_000L, Mission.SQUATS, 74, "done")
        val b = MissionLog(1_000_000L, Mission.STEPS, 600, "plain")
        assertEquals(a, MissionLog.parse(a.line()))
        val parsed = BedsideLogs.parseMissions(a.line() + "\n" + "junk\n" + b.line() + "\n\n")
        assertEquals(listOf(b, a), parsed)
        val now = 200L * 86_400_000L
        val kept = BedsideLogs.keep(listOf(MissionLog(now - 121L * 86_400_000L, Mission.STEPS, 30, "done"), MissionLog(now - 86_400_000L, Mission.STEPS, 30, "done")), { it.t }, now)
        assertEquals(1, kept.size)
        assertEquals("45 s", BedsideLogs.secs(45))
        assertEquals("1 min 12 s", BedsideLogs.secs(72))
        assertEquals("10 min", BedsideLogs.secs(600))
    }

    // ---------------------------------------------------------------- P18 wake proof

    /** Beats a second at [bpm] from [from] until [to] (exclusive). */
    private fun ProofWatch.beats(from: Long, to: Long, bpm: (Long) -> Int = { 56 }) {
        var t = from
        while (t < to) { beat(t, bpm(t)); t += 1000 }
    }

    @Test fun ringsAgainAfterFiveStillMinutesAtTheSleepingLevel() {
        val w = ProofWatch(0, 55)
        w.beats(0, 300_001)
        assertEquals(ProofState.WATCHING, w.check(299_999))
        assertEquals(56, w.avg)
        assertEquals(ProofState.RING, w.check(300_000))
        // one watch rings once: the next stop starts a new watch
        assertTrue(w.fired)
        assertEquals(ProofState.OVER, w.check(300_001))
    }

    @Test fun motionOrARiseStartsTheFiveMinutesAgain() {
        val moved = ProofWatch(0, 55)
        moved.beats(0, 420_001)
        moved.moved(120_000)
        assertEquals(120_000L, moved.stillSince)
        assertEquals(ProofState.WATCHING, moved.check(419_999))
        assertEquals(ProofState.RING, moved.check(420_000))
        // a rise over the level + 5 bpm (a 30-second average over 60) for a minute at minute 3
        val rose = ProofWatch(0, 55)
        rose.beats(0, 600_001) { t -> if (t in 180_000 until 240_000) 72 else 56 }
        val since = rose.stillSince
        assertTrue("still since $since", since in 240_000L..270_000L)
        assertEquals(ProofState.WATCHING, rose.check(300_000))
        assertEquals(ProofState.WATCHING, rose.check(since + ProofWatch.STILL_MS - 1))
        assertEquals(ProofState.RING, rose.check(since + ProofWatch.STILL_MS))
        // a little over the middle but within 5 bpm still counts as asleep
        val near = ProofWatch(0, 55)
        near.beats(0, 300_001) { 60 }
        assertEquals(ProofState.RING, near.check(300_000))
    }

    @Test fun noLiveBeatMeansTheCheckIsOff() {
        val none = ProofWatch(0, 55)
        assertEquals(ProofState.NO_BEAT, none.check(400_000))
        val gap = ProofWatch(0, 55)
        gap.beats(0, 60_000)
        // 40 seconds without a beat: the check is off, and the still stretch starts again when beats come back
        assertEquals(ProofState.NO_BEAT, gap.check(90_000))
        gap.beats(100_000, 500_001)
        assertEquals(100_000L, gap.stillSince)
        assertEquals(ProofState.WATCHING, gap.check(399_999))
        assertEquals(ProofState.RING, gap.check(400_000))
        // beats before the stop do not count
        val early = ProofWatch(10_000, 55)
        early.beat(5_000, 56)
        assertNull(early.lastBeat)
    }

    @Test fun theWatchEndsTwentyMinutesAfterStop() {
        val w = ProofWatch(60_000, 55)
        w.beats(60_000, 60_000 + ProofWatch.WINDOW_MS + 10_000) { 80 }
        assertEquals(ProofState.WATCHING, w.check(60_000 + ProofWatch.WINDOW_MS))
        assertEquals(ProofState.OVER, w.check(60_000 + ProofWatch.WINDOW_MS + 1))
        assertFalse(w.fired)
    }

    @Test fun theMiddleIsTheNightsLiveMedianElseTheRestingRate() {
        val m = LiveMiddle()
        assertNull(m.median())
        repeat(300) { m.add(52) }
        repeat(200) { m.add(58) }
        repeat(150) { m.add(66) }
        m.add(500) // out of range: dropped
        assertEquals(650, m.n)
        assertEquals(58, m.median())
        assertEquals(58 to "live", Proof.middle(m, 61))
        val short = LiveMiddle().apply { repeat(100) { add(50) } }
        assertEquals(61 to "rest", Proof.middle(short, 61))
        assertNull(Proof.middle(short, null))
        assertNull(Proof.middle(null, null))
    }

    @Test fun theProofLogRoundTripsAndCountsTheWeek() {
        val day = 86_400_000L
        val now = 30 * day
        val l = listOf(ProofLog(now - 8 * day, 55, 320), ProofLog(now - 2 * day, 56, 301), ProofLog(now - 3_600_000, 54, 600))
        assertEquals(l, BedsideLogs.parseProofs(l.reversed().joinToString("\n") { it.line() }))
        assertNull(ProofLog.parse("1,2"))
        assertEquals(2, BedsideLogs.proofsWeek(l, now))
        assertEquals(java.time.LocalDate.of(1970, 1, 31), BedsideLogs.day(now + 1, ZoneOffset.UTC))
    }

    // ---------------------------------------------------------------- words

    @Test fun theWordsStayPlain() {
        val all = WindWay.entries.flatMap { listOf(it.label, it.what) } + WindDown.WORDS + WindDown.PARTS +
            Mission.entries.map { it.label } + BedsideText.FEATURES.keys + BedsideText.PRIVACY +
            listOf(Missions.task(MissionUi(Mission.STEPS, 3, 0)), Missions.task(MissionUi(Mission.SQUATS, 3, 0)))
        val banned = listOf("!", "score", "level up", "points", "streak", "diagnos", "insomnia", "disorder", "apnea", "apnoea")
        for (t in all) for (b in banned) assertFalse("\"$t\" has \"$b\"", t.lowercase().contains(b))
        assertTrue(BedsideText.PRIVACY.contains("Nothing leaves the phone"))
    }
}
