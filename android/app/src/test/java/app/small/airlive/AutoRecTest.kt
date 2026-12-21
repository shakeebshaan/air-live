package app.small.airlive

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 4.15.2 Record by itself (user ask: "Automatically record"): the start, stop and keep decisions as a pure state machine on
 * made-up activity changes, auto-pause pauses, batteries and routes; D9's overlap check; the switch, the permissions it
 * needs and the words of its row and notification.
 */
class AutoRecTest {
    private val min = 60_000L
    private val t0 = 1_800_000_000_000L
    private val env = AutoRecEnv(now = t0)

    private fun m(at: Long, what: Doing) = DoingMark(at, what, 'g')

    /** A walk began at [at] (what the receiver does): the step and, when it starts, the state with the recording running. */
    private fun walk(st: AutoRecState, at: Long, e: AutoRecEnv = env.copy(now = at), what: Doing = Doing.WALK): AutoRecStep {
        val s = AutoRecMachine.mark(st, m(at, what), e)
        return if (s.start != null) s.copy(st = s.st.copy(auto = at + 1_000, mode = s.start)) else s
    }

    // ------------------------------------------------------------ start

    @Test fun enterWalkingRunningOrCyclingStartsOne() {
        for (d in listOf(Doing.WALK, Doing.RUN, Doing.BIKE)) {
            val s = AutoRecMachine.mark(AutoRecState(), m(t0, d), env)
            assertEquals(d, s.start)
            assertNull(s.why)
            assertEquals(t0, s.st.moveAt)
        }
    }

    @Test fun aVehicleOrStillNeverStartsOne() {
        for (d in listOf(Doing.VEHICLE, Doing.STILL)) {
            val s = AutoRecMachine.mark(AutoRecState(), m(t0, d), env)
            assertNull(s.start)
            assertEquals(NoStart.NOT_A_MOVE, s.why)
            assertEquals(t0, s.st.stillSince)
        }
    }

    @Test fun switchedOffOrAlreadyRecordingStartsNothing() {
        assertEquals(NoStart.OFF, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(on = false)).why)
        assertEquals(NoStart.RECORDING, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.RUN), env.copy(recording = true)).why)
        // a walk reported 11 minutes late starts nothing
        assertEquals(NoStart.STALE, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(now = t0 + 11 * min)).why)
    }

    @Test fun battery9PercentNotChargingStartsNothingCharging() {
        // 5.1.3: the line is 20 % now (BatteryGuard), and under it Auto record rests for the day (HeatTest)
        val low = AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(battery = 9, charging = false))
        assertNull(low.start)
        assertEquals(NoStart.BATTERY, low.why)
        assertEquals(Doing.WALK, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(battery = 9, charging = true)).start)
        assertEquals(NoStart.BATTERY, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(battery = 19, charging = false)).why)
        assertEquals(Doing.WALK, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(battery = 20, charging = false)).start)
        assertEquals(Doing.WALK, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(battery = null)).start)
    }

    @Test fun demoModeStartsNothing() {
        assertEquals(NoStart.DEMO, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(demo = true)).why)
    }

    @Test fun aMissingPermissionStartsNothing() {
        assertEquals(NoStart.PERMISSION, AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env.copy(missing = Perm.LOCATION_ALWAYS)).why)
    }

    // ------------------------------------------------------------ stop

    @Test fun threeMinutesStillStopsTheOneThatStartedByItselfWhereTheStillnessBegan() {
        var st = walk(AutoRecState(), t0).st
        val start = st.auto!!
        st = AutoRecMachine.mark(st, m(t0 + 20 * min, Doing.STILL), env).st
        assertNull(AutoRecMachine.stopAt(st, t0 + 22 * min, true, start, null, null))
        assertNull(AutoRecMachine.stopAt(st, t0 + 23 * min - 1, true, start, null, null))
        assertEquals(t0 + 20 * min, AutoRecMachine.stopAt(st, t0 + 23 * min, true, start, null, null))
        // in a vehicle counts as still too
        var v = walk(AutoRecState(), t0).st
        v = AutoRecMachine.mark(v, m(t0 + 9 * min, Doing.VEHICLE), env).st
        assertEquals(t0 + 9 * min, AutoRecMachine.stopAt(v, t0 + 12 * min, true, v.auto, null, null))
    }

    @Test fun autoPausesStillTestStopsItTooAndAMoveCancelsTheStop() {
        val st = walk(AutoRecState(), t0).st
        val start = st.auto!!
        // auto-pause found them standing at 30 min: 3 minutes on it stops there
        assertEquals(t0 + 30 * min, AutoRecMachine.stopAt(st, t0 + 33 * min, true, start, t0 + 30 * min, null))
        assertNull(AutoRecMachine.stopAt(st, t0 + 32 * min, true, start, t0 + 30 * min, null))
        // activity recognition saw a walk after the pause began (GPS lost indoors): no stop
        val moved = AutoRecMachine.mark(st, m(t0 + 31 * min, Doing.WALK), env.copy(recording = true)).st
        assertNull(AutoRecMachine.stopAt(moved, t0 + 40 * min, true, start, t0 + 30 * min, null))
        // still per activity recognition, but the GPS saw them move after it: 3 min from the last GPS move
        val still = AutoRecMachine.mark(st, m(t0 + 30 * min, Doing.STILL), env).st
        assertNull(AutoRecMachine.stopAt(still, t0 + 33 * min, true, start, null, t0 + 31 * min))
        assertEquals(t0 + 31 * min, AutoRecMachine.stopAt(still, t0 + 34 * min, true, start, null, t0 + 31 * min))
        assertEquals(t0 + 30 * min, AutoRecMachine.stopAt(still, t0 + 40 * min, true, start, null, t0 + 29 * min))
        // a move after the still mark clears it
        val again = AutoRecMachine.mark(still, m(t0 + 32 * min, Doing.RUN), env.copy(recording = true))
        assertNull(again.st.stillSince)
        assertNull(again.start)
        assertEquals(NoStart.RECORDING, again.why)
    }

    @Test fun aRideCalledAVehicleGoesOnWhileTheGpsMoves() {
        var st = walk(AutoRecState(), t0, what = Doing.BIKE).st
        val start = st.auto!!
        st = AutoRecMachine.mark(st, m(t0 + 10 * min, Doing.VEHICLE), env).st
        // fixes every second at 6 m/s from 9 min to 20 min
        val ride = (9 * 60..20 * 60).map { Pt(t0 + it * 1_000L, 17.0 + it * 0.00005, 78.0, spd = 6f) }
        val moved = AutoRecMachine.gpsMovedAt(ride, st.stillSince!!)
        assertEquals(t0 + 20 * min, moved)
        assertNull(AutoRecMachine.stopAt(st, t0 + 20 * min, true, start, null, moved))
        // then standing (0.2 m/s) from 20 min: the stop comes 3 min later, cut where the moving ended
        val stand = ride + (20 * 60 + 1..24 * 60).map { Pt(t0 + it * 1_000L, 17.0 + 1200 * 0.00005, 78.0, spd = 0.2f) }
        val last = AutoRecMachine.gpsMovedAt(stand, st.stillSince!!)
        assertEquals(t0 + 20 * min, last)
        assertNull(AutoRecMachine.stopAt(st, t0 + 23 * min - 1, true, start, null, last))
        assertEquals(t0 + 20 * min, AutoRecMachine.stopAt(st, t0 + 23 * min, true, start, null, last))
        // fixes with no GPS speed: 30 m in 30 s is moving, a few metres of wander is not
        val walkNoSpd = (0..120).map { Pt(t0 + it * 1_000L, 17.0 + it * 0.0000135, 78.0) }
        assertEquals(t0 + 120_000, AutoRecMachine.gpsMovedAt(walkNoSpd, t0))
        val wander = (0..120).map { Pt(t0 + it * 1_000L, 17.0 + (it % 3) * 0.00002, 78.0) }
        assertNull(AutoRecMachine.gpsMovedAt(wander, t0))
        // nothing after the still mark
        assertNull(AutoRecMachine.gpsMovedAt(ride, t0 + 30 * min))
    }

    @Test fun aRecordingYouStartedIsNeverStoppedByItself() {
        // no recording started by itself: still for an hour stops nothing
        val still = AutoRecMachine.mark(AutoRecState(), m(t0, Doing.STILL), env).st
        assertNull(AutoRecMachine.stopAt(still, t0 + 60 * min, true, t0 - min, t0, t0 - 30_000))
        // one started by itself is running in memory, but the recording on is another (yours, started after it ended)
        val auto = walk(AutoRecState(), t0).st.let { AutoRecMachine.mark(it, m(t0 + 5 * min, Doing.STILL), env).st }
        assertNull(AutoRecMachine.stopAt(auto, t0 + 60 * min, true, t0 + 30 * min, null, null))
        assertNull(AutoRecMachine.stopAt(auto, t0 + 60 * min, false, auto.auto, null, null))
        // and a recording you started keeps whatever it holds
        val (n, keep) = AutoRecMachine.stopped(auto, t0 + 30 * min, null, 60, 20.0, t0 + 31 * min)
        assertTrue(keep)
        assertEquals(auto, n)
    }

    @Test fun stopTappedHoldsTheNextStartUntilThreeMinutesStillThenAMove() {
        val st = walk(AutoRecState(), t0).st
        val (held, keep) = AutoRecMachine.stopped(st, st.auto!!, null, 8 * 60, 8 * 60 * 1.4, t0 + 8 * min)
        assertTrue(keep)
        assertTrue(held.held)
        assertNull(held.auto)
        // still walking: no start
        assertEquals(NoStart.HELD, AutoRecMachine.mark(held, m(t0 + 9 * min, Doing.WALK), env.copy(now = t0 + 9 * min)).why)
        // still 2 minutes, then a walk: still held
        val s1 = AutoRecMachine.mark(held, m(t0 + 10 * min, Doing.STILL), env).st
        val w1 = AutoRecMachine.mark(s1, m(t0 + 12 * min, Doing.WALK), env.copy(now = t0 + 12 * min))
        assertNull(w1.start)
        assertEquals(NoStart.HELD, w1.why)
        assertTrue(w1.st.held)
        // still 3 minutes, then a walk: it starts again
        val s2 = AutoRecMachine.mark(w1.st, m(t0 + 13 * min, Doing.STILL), env).st
        val w2 = AutoRecMachine.mark(s2, m(t0 + 16 * min, Doing.WALK), env.copy(now = t0 + 16 * min))
        assertEquals(Doing.WALK, w2.start)
        assertFalse(w2.st.held)
        // stopped by itself (a cut) holds nothing
        val (free, _) = AutoRecMachine.stopped(st, st.auto!!, t0 + 7 * min, 7 * 60, 7 * 60 * 1.4, t0 + 10 * min)
        assertFalse(free.held)
    }

    // ------------------------------------------------------------ keep

    @Test fun fourMinuteWalkDroppedSixMinuteWalkKept() {
        val st = walk(AutoRecState(), t0).st
        val start = st.auto!!
        val (a, keep4) = AutoRecMachine.stopped(st, start, t0 + 4 * min, 4 * 60, 4 * 60 * 1.3, t0 + 7 * min)
        assertFalse(keep4)
        assertEquals(listOf(start), a.left)
        assertTrue(a.kept.isEmpty())
        val (b, keep6) = AutoRecMachine.stopped(st, start, t0 + 6 * min, 6 * 60, 6 * 60 * 1.3, t0 + 9 * min)
        assertTrue(keep6)
        assertEquals(listOf(start), b.kept)
        assertTrue(b.left.isEmpty())
        // slower than a walk (0.8 m/s for 10 min): dropped; a 6 min ride kept
        assertFalse(AutoRecMachine.stopped(st, start, t0, 600, 480.0, t0).second)
        val ride = walk(AutoRecState(), t0, what = Doing.BIKE).st
        assertTrue(AutoRecMachine.stopped(ride, ride.auto!!, t0, 360, 360 * 5.0, t0).second)
        // the speed is over the moving time: 10 min with 4 min auto-paused at crossings, 480 m in 6 moving min is a walk
        assertTrue(AutoRecMachine.stopped(st, start, t0, 600, 480.0, t0, movingSecs = 360).second)
        assertFalse(AutoRecMachine.stopped(st, start, t0, 600, 480.0, t0, movingSecs = 0).second)
        // D9's after-the-fact rule is unchanged (its legs have no pauses)
        assertTrue(AutoWorkout.passes(Doing.WALK, 300, 300.0))
        assertFalse(AutoWorkout.passes(Doing.WALK, 299, 600.0))
        assertFalse(AutoWorkout.passes(Doing.VEHICLE, 600, 6000.0))
    }

    @Test fun shortOnesLeftOutAreCountedForToday() {
        val zone = ZoneOffset.UTC
        val day = LocalDate.of(2027, 1, 15)
        val noon = day.atTime(12, 0).toInstant(zone).toEpochMilli()
        val st = AutoRecState(left = listOf(noon - 24 * 60 * min, noon - 60 * min, noon))
        assertEquals(2, AutoRecMachine.leftOn(st, day, zone))
        // older than 2 days are forgotten when the next is added
        val a = walk(AutoRecState(left = listOf(noon - 3 * 24 * 60 * min, noon - 60 * min)), noon).st
        val (n, _) = AutoRecMachine.stopped(a, a.auto!!, noon + min, 60, 60.0, noon + 2 * min)
        assertEquals(listOf(noon - 60 * min, a.auto), n.left)
        assertEquals("2 short ones left out today: under 5 min, or slower than a walk.", AutoRecWords.left(2))
        assertEquals("1 short one left out today: under 5 min, or slower than a walk.", AutoRecWords.left(1))
        assertNull(AutoRecWords.left(0))
    }

    // ------------------------------------------------------------ D9

    @Test fun d9SkipsALegThatOverlapsASavedRecordingOrTheOneRunning() {
        val saved = listOf(SessionMeta(t0, t0 + 30 * min, 3000.0, 1800))
        // the same walk, D9's leg from the trail (it starts and ends a little apart from the recording)
        assertTrue(AutoRecMachine.overlaps(saved, t0 - min, t0 + 25 * min))
        assertTrue(AutoRecMachine.overlaps(saved, t0 + 29 * min, t0 + 40 * min))
        // D9's own earlier save (same start) still counts
        assertTrue(AutoRecMachine.overlaps(saved, t0, t0 + 30 * min))
        // before and after: saved as before
        assertFalse(AutoRecMachine.overlaps(saved, t0 - 20 * min, t0 - min))
        assertFalse(AutoRecMachine.overlaps(saved, t0 + 30 * min, t0 + 50 * min))
        // the recording running since 60 min
        assertTrue(AutoRecMachine.overlaps(saved, t0 + 50 * min, t0 + 65 * min, running = t0 + 60 * min))
        assertFalse(AutoRecMachine.overlaps(saved, t0 + 40 * min, t0 + 55 * min, running = t0 + 60 * min))
        // the rule itself is D9's
        assertTrue(AutoWorkout.passes(Doing.RUN, 300, 300.0))
        assertFalse(AutoWorkout.passes(Doing.VEHICLE, 3000, 30_000.0))
    }

    // ------------------------------------------------------------ the switch, permissions, state, words

    @Test fun onByDefaultOffOnlyBySwitch() {
        assertTrue(AutoRecRule.on(OutUi()))
        assertFalse(AutoRecRule.on(OutUi(prefs = mapOf(AutoRecRule.KEY to "0"))))
        val st = AutoRecState(auto = t0, mode = Doing.WALK, stillSince = t0 + min, held = true, kept = listOf(t0 - min))
        val off = AutoRecMachine.off(st)
        assertNull(off.auto)
        assertFalse(off.held)
        assertEquals(st.kept, off.kept)
    }

    @Test fun permissionsAskedInOrderAllTheTimeNotNeededOnScreen() {
        val all = allOn(35)
        assertNull(AutoRecRule.missing(all))
        fun without(vararg p: String) = all.copy(granted = all.granted - p.toSet())
        assertEquals(Perm.ACTIVITY, AutoRecRule.missing(without(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.POST_NOTIFICATIONS)))
        assertEquals(Perm.LOCATION, AutoRecRule.missing(without(Manifest.permission.ACCESS_FINE_LOCATION)))
        val bg = without(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        assertEquals(Perm.LOCATION_ALWAYS, AutoRecRule.missing(bg))
        assertNull(AutoRecRule.missing(bg, onScreen = true))
        assertEquals(Perm.NOTIFY, AutoRecRule.missing(without(Manifest.permission.POST_NOTIFICATIONS)))
        // Android 12: no notification permission to ask
        assertNull(AutoRecRule.missing(allOn(31).let { it.copy(granted = it.granted - Manifest.permission.POST_NOTIFICATIONS) }))
    }

    @Test fun stateLineRoundTrips() {
        val st = AutoRecState(t0, Doing.BIKE, t0 + min, t0 - min, true, listOf(1L, 2L), listOf(3L))
        assertEquals(st, AutoRecState.parse(st.line()))
        assertEquals(AutoRecState(), AutoRecState.parse(AutoRecState().line()))
        assertEquals(AutoRecState(), AutoRecState.parse(null))
        assertEquals(AutoRecState(), AutoRecState.parse("garbage"))
    }

    @Test fun outOfOrderChangesAreIgnored() {
        val st = AutoRecMachine.mark(AutoRecState(), m(t0, Doing.WALK), env).st
        assertEquals(NoStart.OUT_OF_ORDER, AutoRecMachine.mark(st, m(t0 - min, Doing.STILL), env).why)
        val still = AutoRecMachine.mark(AutoRecState(), m(t0, Doing.STILL), env).st
        assertEquals(NoStart.OUT_OF_ORDER, AutoRecMachine.mark(still, m(t0 - min, Doing.WALK), env).why)
    }

    @Test fun theRowAndTheNotificationSayWhatHappens() {
        val u = AutoRecUi()
        assertEquals("Starts when you walk, run or ride, stops 3 min after you stop. Keeps walks of 5 min or more.", AutoRecWords.sub(true, null, u))
        assertTrue(AutoRecWords.sub(false, null, u).startsWith("Off"))
        assertEquals("Needs location all the time: tap Turn on below", AutoRecWords.sub(true, Perm.LOCATION_ALWAYS, u))
        assertTrue(AutoRecWords.sub(true, null, u.copy(battery = 8)).contains("under 20 %"))
        assertTrue(AutoRecWords.sub(true, null, u.copy(battery = 8, charging = true)).startsWith("Starts"))
        assertTrue(AutoRecWords.sub(true, null, u.copy(held = true)).startsWith("Waiting"))
        assertTrue(AutoRecWords.sub(true, Perm.ACTIVITY, u.copy(playServices = false)).contains("Google Play services"))
        for (t in listOf(AutoRecWords.sub(true, null, u), AutoRecWords.left(3)!!, AutoRecWords.running("10:42"), AUTO_REC_INFO.how)) assertFalse(t.contains('!'))
        val (_, line) = RecordPlan.text(132, true, true, 1240.0, 600, byItself = true)
        assertTrue(line, line.startsWith("Started by itself") && line.endsWith("tap Stop to end"))
        assertFalse(RecordPlan.text(132, true, true, 1240.0, 600).second.contains("by itself"))
        // its (i) sheet is a feature, not a number
        assertTrue(Explain.feature(AUTO_REC_INFO) != null && Explain.num(AUTO_REC_INFO) == null)
    }
}
