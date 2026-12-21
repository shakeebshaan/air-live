package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * 4.3 fork PINGS logic: H21 rounds bar, H4 chip, H9 voice coach planner, H10 briefs and the bedtime plan, H13 reminders,
 * H15 wake detector and window, H16 the fade, the record service's media type and the sounds made in code. Made-up
 * values only (an invented UTC day).
 */
class OutPingTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 1, 10)
    private fun at(h: Int, m: Int, s: Int = 0, d: LocalDate = day): Long = d.atStartOfDay(zone).plusSeconds(h * 3600L + m * 60L + s).toInstant().toEpochMilli()

    // ---------------------------------------------------------------- H21

    @Test fun roundsBarCutsFinishedPhasesAndGuessesTheCurrentOne() {
        val run = IntervalRun(work = 160, rest = 120, round = 2, phase = IntervalPhase.REST, phaseSecs = 30, secs = 260, bpm = 140, works = listOf(90, 80), rests = listOf(60))
        val r = RoundsNote.of(run)!!
        assertEquals(listOf(90, 60, 80, 60), r.segs.map { it.secs })
        assertEquals(listOf(true, false, true, false), r.segs.map { it.work })
        assertTrue(r.segs.last().current)
        assertEquals(290, r.max)
        assertEquals(260, r.progress)
        assertEquals(listOf(150), r.points) // round 2 starts after work 1 and rest 1
        assertEquals("R2 rest", r.chip)
        assertEquals("Round 2 · rest to 120", r.title)
        assertTrue(r.text.startsWith("140 bpm · 0:30 in this rest"))
    }

    @Test fun roundsBarFirstPhaseGrowsPastItsGuess() {
        val r = RoundsNote.of(IntervalRun(work = 160, rest = 120, phaseSecs = 75, secs = 75, bpm = 150))!!
        assertEquals(listOf(75), r.segs.map { it.secs })
        assertEquals(r.max, r.progress)
        val early = RoundsNote.of(IntervalRun(work = 160, rest = 120, phaseSecs = 10, secs = 10, bpm = null, noReadingS = 10))!!
        assertEquals(RoundsNote.GUESS_S, early.max)
        assertTrue(early.text.startsWith("waiting for the band's beat"))
    }

    @Test fun roundsBarKeepsTheNewestTwelveAndNothingWithoutTargets() {
        val r = RoundsNote.of(IntervalRun(work = 160, rest = 120, round = 11, works = List(10) { 60 }, rests = List(10) { 40 }, phaseSecs = 5))!!
        assertEquals(RoundsNote.KEEP, r.segs.size)
        assertNull(RoundsNote.of(IntervalRun(work = 0, rest = 0, bad = "Pick a work number at least 10 above the rest number.")))
        assertNull(RoundsNote.of(IntervalRun(work = 160, rest = 120, done = true)))
    }

    // ---------------------------------------------------------------- H4

    @Test fun chipOnlyWithAFreshBeatAndPromotionOnlyOnAndroid16ForWhatTheWearerStarted() {
        assertEquals("72 bpm", LiveNote.chip(72, true))
        assertNull(LiveNote.chip(72, false))
        assertNull(LiveNote.chip(null, true))
        assertTrue(LiveNote.promote(36, on = true, userStarted = true))
        assertFalse(LiveNote.promote(35, on = true, userStarted = true))
        assertFalse(LiveNote.promote(36, on = false, userStarted = true))
        assertFalse(LiveNote.promote(36, on = true, userStarted = false))
    }

    // ---------------------------------------------------------------- H9

    private fun runCoach(cfg: CoachCfg, secs: Int, f: (Int) -> CoachIn): List<Pair<Int, String>> {
        val c = Coach(cfg)
        return (0 until secs).mapNotNull { i -> c.feed(f(i))?.let { i to it } }
    }

    @Test fun coachCallsAZoneOnlyOnceItHeld20Seconds() {
        val t0 = at(8, 0)
        val calls = runCoach(CoachCfg(paceMin = 0), 120) { i ->
            // zone 2 from the start, a 10-second flicker into zone 3 at 60 s, zone 3 for good from 90 s
            val z = when { i in 60..69 -> 3; i >= 90 -> 3; else -> 2 }
            CoachIn(t0 + i * 1000L, i.toLong(), if (z == 3) 145 else 128, z, emptyList(), null, null)
        }
        assertEquals(listOf(20 to "Zone 2, heart 128", 110 to "Zone 3, heart 145"), calls)
    }

    @Test fun coachKmCallsWaitForTheGapAndAreNeverDropped() {
        val t0 = at(8, 0)
        val s1 = Split(1, 341, 142)
        val s2 = Split(2, 330, null)
        val calls = runCoach(CoachCfg(zone = false, paceMin = 0), 60) { i ->
            val sp = when { i >= 5 -> listOf(s1, s2, Split(3, 100, 150, metres = 300.0)); i >= 2 -> listOf(s1); else -> emptyList() }
            CoachIn(t0 + i * 1000L, i.toLong(), 150, 3, sp, 2300.0, i.toLong())
        }
        assertEquals(listOf(2 to "Kilometre 1, 5 minutes 41. Average heart 142.", 17 to "Kilometre 2, 5 minutes 30."), calls) // the partial km is not called
    }

    @Test fun coachTimeCallsEveryFiveMinutesWithDistanceAndPace() {
        val t0 = at(8, 0)
        val calls = runCoach(CoachCfg(zone = false, splits = false, paceMin = 5), 601) { i ->
            CoachIn(t0 + i * 1000L, i.toLong(), 150, 3, emptyList(), i * 3.0, i.toLong())
        }
        assertEquals(2, calls.size)
        assertEquals(300, calls[0].first)
        assertEquals("5 minutes. 0.9 kilometres, average pace 5 minutes 33 per kilometre. Heart 150.", calls[0].second)
        assertEquals("10 minutes. 1.8 kilometres, average pace 5 minutes 33 per kilometre. Heart 150.", calls[1].second)
    }

    @Test fun coachDropsATimeCallThatWouldComeAMinuteLate() {
        val t0 = at(8, 0)
        val zoneThenTime = runCoach(CoachCfg(zone = true, splits = false, paceMin = 1), 61) { i -> CoachIn(t0 + i * 1000L, i.toLong(), 120, 2, emptyList(), null, null) }
        assertEquals(listOf(20 to "Zone 2, heart 120", 60 to "1 minute. Heart 120."), zoneThenTime)
        // six km calls at 300 s hold the line for 75 s: the 5-minute time call waiting behind them goes stale and is dropped
        val sp = List(6) { Split(it + 1, 300, 150) }
        val calls = runCoach(CoachCfg(zone = false, splits = true, paceMin = 5), 420) { i ->
            CoachIn(t0 + i * 1000L, i.toLong(), 150, 3, if (i >= 300) sp else emptyList(), 6000.0, i.toLong())
        }
        assertEquals(listOf(300, 315, 330, 345, 360, 375), calls.map { it.first })
        assertTrue(calls.none { it.second.startsWith("5 minutes.") })
    }

    @Test fun spokenTimes() {
        assertEquals("48 seconds", Coach.dur(48))
        assertEquals("5 minutes 41", Coach.dur(341))
        assertEquals("1 minute", Coach.dur(60))
        assertEquals("1 hour 2 minutes", Coach.dur(3720))
        assertEquals("Below zone 1, heart 95", Coach.zoneLine(0, 95))
    }

    // ---------------------------------------------------------------- H10

    private fun night(endH: Int, endM: Int, inBed: Int, asleep: Int, d: LocalDate): Sleep {
        val end = Instant.ofEpochMilli(at(endH, endM, d = d))
        return Sleep(end.minusSeconds(inBed * 60L), end, asleep)
    }

    @Test fun bedtimeFromTheUsualWakeTheNeedSomeDebtAndTheUsualAwakeTime() {
        val ns = listOf(night(6, 50, 500, 480, day.minusDays(2)), night(7, 0, 520, 490, day.minusDays(1)), night(7, 10, 470, 445, day))
        val p = Brief.bedPlan(ns, 480, 100, zone)!!
        assertEquals(7 * 60, p.wakeMin)
        assertEquals(25, p.awake) // median of 20, 30, 25
        assertEquals(60, p.extra) // an hour of the 100 minutes owed
        assertEquals(21 * 60 + 35, p.bedMin) // 07:00 - 8 h - 60 - 25
        assertEquals("In bed by 21:35 to wake at 07:00", p.line())
        val none = Brief.bedPlan(ns, 480, 0, zone)!!
        assertEquals(0, none.extra)
        assertEquals(22 * 60 + 35, none.bedMin)
        assertNull(Brief.bedPlan(ns.take(2), 480, 100, zone))
    }

    @Test fun bedtimeWakeTimesAcrossMidnightKeepTheirOrder() {
        val ns = listOf(night(23, 50, 400, 380, day.minusDays(3)), night(0, 10, 400, 380, day.minusDays(1)), night(0, 20, 400, 380, day))
        assertEquals(10, Brief.bedPlan(ns, 360, 0, zone)!!.wakeMin) // 00:10, not a median near noon
    }

    @Test fun nextAtTodayIfAheadElseTomorrow() {
        assertEquals(at(7, 30), Brief.nextAt(at(7, 0), 7 * 60 + 30, zone))
        assertEquals(at(6, 0, d = day.plusDays(1)), Brief.nextAt(at(7, 0), 6 * 60, zone))
    }

    @Test fun morningBriefSaysReadinessLastNightAndOneInsight() {
        val n = night(7, 0, 460, 432, day)
        val ins = Ins(today = day, readiness = Readiness(74, "STEADY", emptyList(), day, 20), sleepScore = SleepScore(81, emptyList(), day),
            debt = Debt(40, 9, 1, emptyList(), 480))
        val b = Brief.morning(ins, day to n, zone)!!
        assertEquals("Readiness 74 · Ready for a normal day", b.title)
        assertTrue(b.text, b.text.startsWith("Slept ${Fmt.dur(432)} (23:20–07:00), sleep score 81."))
        assertTrue(b.text.contains("Sleep debt ${Fmt.dur(40)} over 9 nights."))
        assertNull(Brief.morning(null, null, zone))
        assertEquals("Last night: ${Fmt.dur(432)} asleep", Brief.morning(null, day to n, zone)!!.title)
    }

    @Test fun insightLineOrder() {
        val base = Ins(today = day, debt = Debt(40, 9, 1, emptyList(), 480))
        assertEquals("Off-day signs: resting +6; HRV -12 %.", Brief.insightLine(base.copy(offDay = OffDay(day, listOf("resting +6", "HRV -12 %", "skin +0.4")))))
        assertEquals("Back to your normal after 3 days.", Brief.insightLine(base.copy(backNormal = BackNormal(day.minusDays(3), 3, true, null))))
        assertEquals("Sleep debt ${Fmt.dur(40)} over 9 nights.", Brief.insightLine(base))
        assertNull(Brief.insightLine(Ins(today = day)))
    }

    @Test fun eveningNudgeSaysWhatItNeedsWithoutNights() {
        assertTrue(Brief.evening(null, 1).text.contains("(1 so far)"))
        val p = BedPlan(21 * 60 + 35, 7 * 60, 480, 60, 25, 3, 100)
        assertEquals("In bed by 21:35 to wake at 07:00", Brief.evening(p, 3).title)
        assertEquals("Bed in 15 minutes", Brief.bedNudge(p).title)
    }

    // ---------------------------------------------------------------- H13

    private fun ri(t: Long, connected: Boolean = true, contact: Boolean? = true, stale: Int = 0, battery: Int? = 60) =
        RemindIn(t, zone, connected, contact, stale, battery, 23 * 60, 7 * 60)

    @Test fun chargeReminderOnceADay() {
        val r = Reminders(charge = true, wrist = false)
        assertEquals(listOf(RemindKind.CHARGE), r.feed(ri(at(9, 0), battery = 18)).map { it.kind })
        assertTrue(r.feed(ri(at(15, 0), battery = 12)).isEmpty())
        assertEquals(1, r.feed(ri(at(9, 0, d = day.plusDays(1)), battery = 15)).size)
        assertTrue(Reminders(charge = true, wrist = false).feed(ri(at(9, 0), connected = false, battery = 10)).isEmpty())
        assertTrue(Reminders(charge = true, wrist = false).feed(ri(at(9, 0), battery = 21)).isEmpty())
    }

    @Test fun wristReminderAfterTenMinutesAwakeAndOncePerTimeOff() {
        val r = Reminders(charge = false, wrist = true)
        val t0 = at(14, 0)
        val got = (0..900).flatMap { i -> r.feed(ri(t0 + i * 1000L, contact = false)) }
        assertEquals(1, got.size)
        assertEquals("It reports no skin contact for 10 minutes.", got[0].text)
        // worn again, then off again: a new reminder
        r.feed(ri(t0 + 901_000L, contact = true))
        val again = (0..700).flatMap { i -> r.feed(ri(t0 + 902_000L + i * 1000L, contact = true, stale = 600 + i)) }
        assertEquals(1, again.size)
        // asleep (01:00 inside 23:00-07:00): none
        val night = Reminders(charge = false, wrist = true)
        assertTrue((0..900).flatMap { i -> night.feed(ri(at(1, 0) + i * 1000L, contact = false)) }.isEmpty())
        assertTrue(Reminders.asleepNow(at(23, 30), zone, 23 * 60, 7 * 60))
        assertFalse(Reminders.asleepNow(at(12, 0), zone, 23 * 60, 7 * 60))
    }

    // ---------------------------------------------------------------- H15

    private fun night55(d: WakeDetector, from: Long, to: Long, bpm: Int = 55) { var t = from; while (t < to) { d.beat(t, bpm); t += 1000 } }

    @Test fun lightMomentNeedsARiseWithMotionInsideTheWindow() {
        val start = at(6, 30); val end = at(7, 0)
        // (a) a rise with motion: rings
        val a = WakeDetector(start, end, null)
        night55(a, at(5, 0), start)
        assertEquals(55, a.base)
        night55(a, start, at(6, 40))
        assertNull(a.check(at(6, 40)))
        var light: Long? = null
        var t = at(6, 40)
        while (t < at(6, 43) && light == null) { a.beat(t, 66); if ((t / 1000) % 10 == 0L) a.moved(t); light = a.check(t); t += 1000 }
        assertNotNull(light)
        assertTrue(light!! - at(6, 40) in 30_000L..70_000L)
        // (b) the same rise without motion: nothing
        val b = WakeDetector(start, end, null)
        night55(b, at(5, 0), at(6, 40))
        var tb = at(6, 40); var lb: Long? = null
        while (tb < at(6, 45)) { b.beat(tb, 66); lb = lb ?: b.check(tb); tb += 1000 }
        assertNull(lb)
        // (c) a rise with motion before the window: nothing (the window has not opened)
        val c = WakeDetector(start, end, null)
        night55(c, at(5, 0), at(6, 0))
        var tc = at(6, 0); var lc: Long? = null
        while (tc < at(6, 5)) { c.beat(tc, 70); c.moved(tc); lc = lc ?: c.check(tc); tc += 1000 }
        assertNull(lc)
    }

    @Test fun noLightMomentWhenTheLinkIsLostOrNoLevelIsKnown() {
        val start = at(6, 30); val end = at(7, 0)
        val d = WakeDetector(start, end, null)
        night55(d, at(5, 0), at(6, 40))
        var t = at(6, 40)
        while (t < at(6, 41, 30)) { d.beat(t, 70); d.moved(t); t += 1000 }
        // the link drops at 06:41:30: two minutes later there is no light moment, only the hard alarm at 07:00
        assertNull(d.check(at(6, 43, 30)))
        val none = WakeDetector(at(6, 30), at(7, 0), null)
        var tn = at(6, 31)
        while (tn < at(6, 33)) { none.beat(tn, 75); none.moved(tn); tn += 1000 }
        assertNull(none.check(at(6, 33))) // armed in the window with no resting value: no level, no light moment
        val rest = WakeDetector(at(6, 30), at(7, 0), 52)
        assertEquals(52, rest.base)
    }

    @Test fun windowIsNeverArmedHalfGone() {
        val (s1, e1) = WakePlan.window(at(22, 0), 7 * 60, 30, zone)
        assertEquals(at(7, 0, d = day.plusDays(1)), e1)
        assertEquals(at(6, 30, d = day.plusDays(1)), s1)
        val (_, e2) = WakePlan.window(at(6, 45), 7 * 60, 30, zone)
        assertEquals(at(7, 0, d = day.plusDays(1)), e2)
        val (_, e3) = WakePlan.window(at(6, 0), 7 * 60, 30, zone)
        assertEquals(at(7, 0), e3)
    }

    /** 5.1.3: the wake window's accelerometer runs from a minute before the window, not all night from arming. */
    @Test fun wakeMotionOnlyAroundTheWindow() {
        val start = at(6, 30); val end = at(7, 0)
        assertFalse(WakePlan.motionNow(at(23, 0, d = day.minusDays(1)), start, end)) // armed the night before: off
        assertFalse(WakePlan.motionNow(at(6, 28), start, end))
        assertTrue(WakePlan.motionNow(at(6, 29), start, end))
        assertTrue(WakePlan.motionNow(at(6, 45), start, end))
        assertFalse(WakePlan.motionNow(end, start, end))
    }

    // ---------------------------------------------------------------- H16

    @Test fun fadeStartsOnceTheHeartHeldItsSleepingLevel() {
        val t0 = at(23, 0)
        val f = SleepFade(t0, null, 56)
        assertEquals(SleepFade.MAX_MIN, f.limitMin)
        var t = t0
        // 70 bpm falling to 54 over the first 15 minutes, then held
        while (t < t0 + 40 * 60_000L && f.fadeAt == null) {
            val m = (t - t0) / 60_000.0
            f.beat(t, (70 - (16 * (m / 15)).coerceAtMost(16.0)).toInt())
            f.tick(t)
            t += 1000
        }
        assertNotNull(f.fadeAt)
        val settled = (f.settledAt!! - t0) / 60_000
        assertTrue("settled at minute $settled", settled in 10..18)
        assertEquals(1f, f.volume(f.fadeAt!! - 1), 0f)
        assertEquals(0.5f, f.volume(f.fadeAt!! + SleepFade.FADE_MS / 2), 0.01f)
        assertTrue(f.over(f.fadeAt!! + SleepFade.FADE_MS))
    }

    @Test fun fadeOnATimerOrAfter45MinutesWithoutALevel() {
        val t0 = at(23, 0)
        val timer = SleepFade(t0, 15, 56)
        timer.tick(t0 + 14 * 60_000L); assertNull(timer.fadeAt)
        timer.tick(t0 + 15 * 60_000L); assertEquals(t0 + 15 * 60_000L, timer.fadeAt)
        val noLevel = SleepFade(t0, null, null)
        assertEquals(SleepFade.FALLBACK_MIN, noLevel.limitMin)
        noLevel.tick(t0 + 45 * 60_000L); assertNotNull(noLevel.fadeAt)
        // a heart that never settles: 90 minutes at the latest
        val never = SleepFade(t0, null, 56)
        var t = t0
        while (t <= t0 + 90 * 60_000L) { never.beat(t, 72); never.tick(t); t += 1000 }
        assertEquals(t0 + 90 * 60_000L, never.fadeAt)
        assertNull(never.settledAt)
    }

    // ---------------------------------------------------------------- the record service's types

    @Test fun mediaPlaybackTypeOnlyWhileSoundsPlay() {
        assertEquals(RecordPlan.CONNECTED_DEVICE or RecordPlan.MEDIA_PLAYBACK, RecordPlan.types(35, btConnect = true, location = false, media = true))
        assertEquals(RecordPlan.CONNECTED_DEVICE, RecordPlan.types(35, btConnect = true, location = false, media = false))
        assertEquals(RecordPlan.MEDIA_PLAYBACK, RecordPlan.types(34, btConnect = false, location = false, media = true))
        // C-1 (critic round 1): never no type; startForeground needs one, so the band link's type is the fallback
        assertEquals(RecordPlan.CONNECTED_DEVICE, RecordPlan.types(34, btConnect = false, location = false, media = false))
    }

    // ---------------------------------------------------------------- sounds made in code

    @Test fun sleepSoundsAreQuietUnclippedAndDifferInBrightness() {
        val stats = SleepSound.entries.associateWith { k ->
            val s = SleepSynth(k, seed = 3)
            val b = ShortArray(SleepSynth.RATE * 2)
            s.fill(b)
            Triple(SoundStats.rms(b), SoundStats.peak(b), SoundStats.brightness(b))
        }
        stats.forEach { (k, v) ->
            assertTrue("$k rms ${v.first}", v.first in 0.02..0.3)
            assertTrue("$k peak ${v.second}", v.second <= SleepSynth.PEAK + 0.001)
        }
        assertTrue(stats[SleepSound.BROWN]!!.third < stats[SleepSound.RAIN]!!.third)
    }

    @Test fun sleepSoundBlocksJoinWithoutAClick() {
        for (k in SleepSound.entries) {
            val s = SleepSynth(k, seed = 5)
            val a = ShortArray(2205); val b = ShortArray(2205)
            s.fill(a); s.fill(b)
            val inside = (1 until a.size).maxOf { kotlin.math.abs(a[it] - a[it - 1]) }
            val join = kotlin.math.abs(b[0] - a.last())
            assertTrue("$k join $join inside $inside", join <= inside)
            // the same seed gives the same sound
            val again = ShortArray(2205); SleepSynth(k, seed = 5).fill(again)
            assertTrue(again.contentEquals(a))
        }
    }

    @Test fun alarmPhraseAndRamp() {
        val p = AlarmSynth.phrase()
        assertEquals(AlarmSynth.RATE * 2, p.size)
        assertTrue(SoundStats.peak(p) <= 0.9)
        assertTrue(SoundStats.rms(p) > 0.02)
        assertEquals(0.15f, AlarmSynth.ramp(0), 0.001f)
        assertEquals(1f, AlarmSynth.ramp(60_000), 0.001f)
        assertEquals(1f, AlarmSynth.ramp(600_000), 0.001f)
    }
}
