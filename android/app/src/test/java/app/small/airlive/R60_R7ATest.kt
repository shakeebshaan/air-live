package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Critic round 7, fork A: heart alerts (C-163 what counts as moving for "High while still"; C-164 the low alert's sleep
 * rule, its repeat, the skin-contact gate and Do Not Disturb) and the circuit with the screen off (C-165). The alert cases
 * feed [MoveGate] and [HeartWatch] the way BurnCtl.cues does each second. Made-up values only.
 */
class R60_R7ATest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 15)
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8)

    /** Made-up zones: age 40, resting 60, so zone 3 starts at 144 bpm. */
    private val zones = Zones(40, 60)
    private val high = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)

    /** One second at a time, as BurnCtl.cues: the moving gate (or, [gated] false, the old rule: steps only), then the watch. */
    private inner class Alerts(val z: Zones?, val cfg: AlertCfg = high, val gated: Boolean = true) {
        val gate = MoveGate()
        val watch = HeartWatch()
        var s = 0L
        val got = ArrayList<Pair<Long, Cue>>()
        fun run(secs: Int, steps: Boolean = false, measuring: Boolean = false, testing: Boolean = false, asleep: Boolean = false, bpm: (Int) -> Int) {
            for (i in 0 until secs) {
                val b = bpm(i)
                val moving = if (gated) gate.moving(s, b, z, steps, measuring, testing) else steps
                watch.feed(s, b, moving, z, cfg, asleep)?.let { got += s to it }
                s++
            }
        }
        fun highs() = got.filter { it.second == Cue.HIGH_STILL }.map { it.first }
        fun lows() = got.filter { it.second == Cue.LOW }.map { it.first }
    }

    // ---------------------------------------------------------------- C-163: "High while still" in the recovery test and stepless efforts

    @Test fun c163TheRecoveryTestsStillTwoMinutesAreNoHighWhileStill() {
        fun session(a: Alerts) {
            a.run(300, steps = true) { 150 } // a hard run (zone 3)
            // the Recovery test: "stay still for 2 minutes", 150 falling to 131 at 120 s (the sample's -19)
            a.run(121, measuring = true) { 150 - it * 19 / 120 }
            a.run(240) { 131 - it / 40 } // the result chimed; still standing, 131 easing to 125
        }
        val old = Alerts(zones, gated = false).also { session(it) }
        assertEquals("the finding: an alert 2 min into the test", listOf(420L), old.highs())
        val now = Alerts(zones).also { session(it) }
        assertEquals(emptyList<Long>(), now.highs())
        // the button with no effort before it: the test's 2 minutes still count as moving
        val button = Alerts(zones).apply { run(121, measuring = true) { 135 - it / 10 } }
        assertEquals(emptyList<Long>(), button.highs())
    }

    /**
     * Round 8 C-174 replaced this test's expectation: with no steps, ride, recording, circuit or test, a spin bike at 150 is
     * indistinguishable from a still body at 150 (a fast rhythm), so it alerts like one (2, 12 and 22 min); recording the
     * session (or a circuit) keeps it and its cool-down quiet, as before.
     */
    @Test fun c163ASpinBikeOrWeightsSessionAndItsCoolDownGiveNoAlertWhenRecorded() {
        fun spin(a: Alerts, rec: Boolean) {
            a.run(20 * 60, steps = rec) { 150 } // no steps on a spin bike, zone 3
            a.run(10 * 60) { 150 - it * 40 / 600 } // the cool-down sitting on it, the recording stopped: 150 down to 110
            a.run(5 * 60) { 98 }
        }
        val oldSpin = Alerts(zones, gated = false).also { spin(it, rec = false) }
        assertEquals("the round-7 finding: at 2 min, then every 10 min, the cool-down too", listOf(120L, 720L, 1320L), oldSpin.highs())
        assertEquals("recorded: quiet, the cool-down too", emptyList<Long>(), Alerts(zones).also { spin(it, rec = true) }.highs())
        assertEquals("not recorded: the heart rate alone is not moving (C-174), as a still body", listOf(120L, 720L, 1320L),
            Alerts(zones).also { spin(it, rec = false) }.highs())
        fun weights(a: Alerts, rec: Boolean) {
            repeat(10) { a.run(40, steps = rec) { 146 }; a.run(80, steps = rec) { 120 } } // 10 sets reaching zone 3, 80 s between at 120
            a.run(8 * 60) { 118 - it / 60 } // the cool-down on the bench
        }
        assertTrue("the old rule fires at the weights", Alerts(zones, gated = false).also { weights(it, rec = false) }.highs().isNotEmpty())
        assertEquals("a circuit or recording: quiet", emptyList<Long>(), Alerts(zones).also { weights(it, rec = true) }.highs())
    }

    @Test fun c163ARunningHeartTestCountsAsMoving() {
        val a = Alerts(zones).apply { run(5 * 60, testing = true) { 130 } }
        assertEquals(emptyList<Long>(), a.highs())
    }

    @Test fun c163TheAlertStillComesWhenReallyStill() {
        // no effort at all: 115 sitting still fires at 2 min, as before
        assertEquals(listOf(120L), Alerts(zones).apply { run(200) { 115 } }.highs())
        // 2 min running in zone 3, then 15 min still at 115: moving for the 10 min after the last zone-3 step (119 + 600),
        // then 2 min (round 8 C-174: the effort needs steps; the same 2 min in zone 3 sitting still alert at once, R60_R8Test)
        val a = Alerts(zones).apply { run(120, steps = true) { 150 }; run(15 * 60) { 115 } }
        assertEquals(listOf(119L + 600L + 1L + 120L), a.highs())
        // without zones the line is the recovery test's effort line, 120 bpm (Engine's recovery.effortMin)
        assertEquals(120, MoveGate.hardFrom(null))
        assertEquals(zones.bounds[2], MoveGate.hardFrom(zones))
    }

    // ---------------------------------------------------------------- C-164: the low alert

    @Test fun c164TheFindingsNightGivesAtMostOneLowAlertInTwoHours() {
        // floor 50, a sleeping rate of 47 to 49 from 00:01 for 2 h: 12 alerts before (one every 10 minutes)
        val w = HeartWatch()
        val cfg = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)
        var n = 0
        for (s in 0L until 2 * 3600L) if (w.feed(s, 47 + ((s / 7) % 3).toInt(), false, null, cfg) == Cue.LOW) n++
        assertTrue("at most 1 low alert in 2 h, got $n", n <= 1)
    }

    @Test fun c164NoLowAlertInsideTheUsualSleepWindowTheWristReminderUses() {
        val cfg = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)
        val plan = BedPlan(bedMin = 23 * 60, wakeMin = 7 * 60, need = 480, extra = 0, awake = 0, nights = 14, owed = 0)
        val w = HeartWatch()
        val from = ms(d.plusDays(1), 0, 1)
        var n = 0
        for (i in 0L until 2 * 3600L) {
            val t = from + i * 1000
            if (w.feed(t / 1000, 47 + ((i / 7) % 3).toInt(), false, null, cfg, AlertSleep.asleep(t, zone, plan)) == Cue.LOW) n++
        }
        assertEquals("the finding's night: none", 0, n)
        // the same window as the wrist reminder (Reminders.asleepNow), 23:00 to 07:00 with no plan yet
        assertTrue(AlertSleep.asleep(from, zone, null))
        assertFalse(AlertSleep.asleep(ms(d, 12), zone, null))
        // a plan that sleeps after midnight (bed 05:10, wake 13:30): asleep at 10:00, awake at 22:00
        val late = plan.copy(bedMin = 5 * 60 + 10, wakeMin = 13 * 60 + 30)
        assertTrue(AlertSleep.asleep(ms(d, 10), zone, late))
        assertFalse(AlertSleep.asleep(ms(d, 22), zone, late))
        assertEquals(Reminders.asleepNow(ms(d, 6, 59), zone, 23 * 60, 7 * 60), AlertSleep.asleep(ms(d, 6, 59), zone, plan))
    }

    @Test fun c164OncePerLowStretchAndAStretchFromSleepNeverAlerts() {
        val cfg = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)
        val a = Alerts(null, cfg)
        a.run(120) { 48 } // awake under the floor: the alert at 60 s
        a.run(300) { 55 } // 5 min over it: the same stretch
        a.run(120) { 48 } // no second alert
        a.run(660) { 55 } // 11 min over the floor end the stretch
        a.run(120) { 48 } // a new stretch: its alert
        assertEquals(listOf(60L, 1260L), a.lows())
        // a stretch that began asleep runs on past the wake: a sleeping low, no alert
        val b = Alerts(null, cfg)
        b.run(600, asleep = true) { 47 }
        b.run(1800) { 48 }
        assertEquals(emptyList<Long>(), b.lows())
    }

    @Test fun c164AReadingWithNoSkinContactIsNoLiveBeat() {
        assertNull(BurnCtl.liveBpm(UiState(connected = true, bpm = 48, hrStaleS = 0, contact = false)))
        assertEquals(48, BurnCtl.liveBpm(UiState(connected = true, bpm = 48, hrStaleS = 0, contact = true)))
        assertEquals(48, BurnCtl.liveBpm(UiState(connected = true, bpm = 48, hrStaleS = 0, contact = null))) // no contact report
        assertNull(BurnCtl.liveBpm(UiState(connected = true, bpm = 48, hrStaleS = 3, contact = true)))
        assertTrue(read("BurnCtl.kt").contains("private fun fresh(s: UiState): Int? = liveBpm(s)"))
    }

    @Test fun c164TheHeartAlertsBuzzIsTheChannelsSoDoNotDisturbSilencesIt() {
        assertFalse("no direct buzz for a heart alert", read("BurnCtl.kt").contains("Buzz.HEART"))
        val ch = read("Nudges.kt").substringAfter("NotificationChannelCompat.Builder(CH_HEART").substringBefore(".build()")
        assertTrue(ch.contains("setVibrationEnabled(true)") && ch.contains("setVibrationPattern(Buzz.HEART)"))
    }

    // ---------------------------------------------------------------- C-165: the circuit with the screen off in a pocket

    @Test fun c165ACircuitCountsAndKeepsItsClocksWithTheScreenOffUntilItsCap() {
        val plan = Plan.DEFAULT // 15 push-ups, 15 squats, 15 pull-ups, 60 s rests
        assertEquals(3 * 15 * 5_000L + 2 * 60_000L + 60_000L, CircuitHold.planMs(plan))
        val cap = CircuitHold.capMs(plan)
        assertEquals(CircuitHold.planMs(plan) + 10 * 60_000L, cap)
        val t0 = ms(d, 18)
        val l = CircuitLive(plan, 1, listOf(15, 9, 0), CircuitLive.Phase.WORK, 0, t0)
        // squats with the phone pocketed, the screen off 5 minutes in: held, the counting sensor listens, the CPU stays awake
        val t = t0 + 5 * 60_000L
        assertTrue(CircuitHold.holds(l, t))
        assertTrue(CircuitHold.listens(work = true, visible = false, held = true))
        assertTrue(CircuitHold.lock(visible = false, held = true))
        assertEquals(t0 + cap - t, CircuitHold.lockMs(l, t))
        // the tick (rest and timed clocks, the cool-down drop) goes on: the record service holds it through the hub's hold
        assertEquals(CircuitHold.WORDS, PhoneSense.holds(UiState(burn = BurnUi(live = l, hold = true))))
        // the rest between sets and the cool-down minute are held too; nothing listens then
        assertTrue(CircuitHold.holds(l.copy(phase = CircuitLive.Phase.REST, left = 40), t))
        assertTrue(CircuitHold.holds(l.copy(phase = CircuitLive.Phase.COOL, coolLeft = 30), t))
        assertFalse(CircuitHold.listens(work = false, visible = false, held = true))
        // at the cap: nothing held, nothing listening with the screen off, no CPU lock, no record service hold
        assertFalse(CircuitHold.holds(l, t0 + cap))
        assertFalse(CircuitHold.listens(work = true, visible = false, held = false))
        assertFalse(CircuitHold.lock(visible = false, held = false))
        assertNull(PhoneSense.holds(UiState(burn = BurnUi(live = l, hold = false))))
        // on screen as before (no CPU lock needed there); the hold ends with the circuit
        assertTrue(CircuitHold.listens(work = true, visible = true, held = false))
        assertFalse(CircuitHold.lock(visible = true, held = true))
        assertFalse(CircuitHold.holds(null, t))
    }

    @Test fun c165TheCapIsThePlansOwnLengthPlusAMarginNeverOver90Minutes() {
        val timed = Plan(listOf(Exercise("Plank", 45, Counting.SECONDS)), restS = 60)
        assertEquals(45_000L + 60_000L + 10 * 60_000L, CircuitHold.capMs(timed))
        val big = Plan(List(12) { Exercise("Skips", 999, Counting.JUMP) }, restS = 600)
        assertEquals(90 * 60_000L, CircuitHold.capMs(big))
    }

    @Test fun c165TheCountingSensorIsNoLongerOnScreenOnly() {
        val ctl = read("BurnCtl.kt")
        assertFalse(ctl.contains("on && visible"))
        assertTrue(ctl.contains("CircuitHold.listens(on, visible, held)"))
        assertTrue(read("Sense.kt").contains("CircuitHold.WORDS"))
    }
}
