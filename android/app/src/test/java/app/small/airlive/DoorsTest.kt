package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** 4.14 fork D: Z9 the read-only door, Z10 the automation commands, Z12 the buzz inbox and the coach paced by buzz (made-up values only). */
class DoorsTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 6)
    private val now = today.atTime(19, 30).toInstant(zone).toEpochMilli()
    private val scores = DoorContract.path("scores")!!
    private val bounds = DoorContract.path("/zones/bounds")!!
    private val todayPath = DoorContract.path("zones/today/")!!

    // ---------------------------------------------------------------- Z9 who may read

    @Test fun aReadNeedsTheSwitchThePermissionAndTheAllowList() {
        val allow = setOf(DoorRules.item("org.example.timer", DoorGroup.SCORES))
        assertEquals(DoorRules.OFF, DoorRules.read(false, "org.example.timer", scores, true, allow))
        assertEquals(DoorRules.NO_APP, DoorRules.read(true, null, scores, true, allow))
        assertEquals(DoorRules.NO_APP, DoorRules.read(true, "", scores, true, allow))
        assertEquals(DoorRules.NO_PATH, DoorRules.read(true, "org.example.timer", DoorContract.path("minutes"), true, allow))
        assertEquals(DoorRules.NO_PERM, DoorRules.read(true, "org.example.timer", scores, false, allow))
        assertEquals(DoorRules.NOT_ALLOWED, DoorRules.read(true, "org.example.other", scores, true, allow))
        assertNull(DoorRules.read(true, "org.example.timer", scores, true, allow))
        // allowed for one group only: the other stays closed
        assertEquals(DoorRules.NOT_ALLOWED, DoorRules.read(true, "org.example.timer", bounds, true, allow))
        assertEquals(DoorRules.NOT_ALLOWED, DoorRules.read(true, "org.example.timer", todayPath, true, allow))
    }

    @Test fun theAllowListRoundTripsAndListsWhoAsked() {
        val set = DoorRules.allowSet("org.example.b|zones; org.example.a|scores;;")
        assertEquals(setOf("org.example.b|zones", "org.example.a|scores"), set)
        assertEquals("org.example.a|scores;org.example.b|zones", DoorRules.allowLine(set))
        assertNull(DoorRules.allowLine(emptySet()))
        assertEquals(listOf("org.example.a" to DoorGroup.SCORES, "org.example.b" to DoorGroup.ZONES), DoorRules.allowed(set + "not a package|scores" + "org.example.c|nothing"))
        val log = listOf(
            DoorLog(1, "org.example.a", "scores", false, DoorRules.NOT_ALLOWED),
            DoorLog(2, "org.example.c", "zones", false, DoorRules.NOT_ALLOWED),
            DoorLog(3, "org.example.c", "zones", false, DoorRules.NOT_ALLOWED),
            DoorLog(4, "org.example.d", "scores", false, DoorRules.NO_PERM),
            DoorLog(5, "org.example.e", "scores", true, "5 rows from scores"),
            DoorLog(6, "", "scores", false, DoorRules.NOT_ALLOWED),
        )
        // newest first, each pair once, the allowed and the not-yet-permitted left out
        assertEquals(listOf("org.example.c" to DoorGroup.ZONES), DoorRules.asked(log, set))
        assertEquals(listOf("org.example.c" to DoorGroup.ZONES, "org.example.a" to DoorGroup.SCORES), DoorRules.asked(log, emptySet()))
        assertEquals(listOf("org.example.c", "org.example.a"), DoorRules.askedApps(log, emptySet()))
        assertEquals(listOf("org.example.c"), DoorRules.askedApps(log, setOf("org.example.a")))
    }

    @Test fun packageNamesAreChecked() {
        assertTrue(DoorRules.isPkg("org.example.timer"))
        assertFalse(DoorRules.isPkg("timer"))
        assertFalse(DoorRules.isPkg("org.example.timer|scores"))
        assertFalse(DoorRules.isPkg(DoorLogs.COACH))
    }

    // ---------------------------------------------------------------- Z9 the numbers for the door

    private fun state(): UiState {
        val bpm = IntArray(1440) { m -> when (m) { in 0 until 600 -> 58; in 600 until 630 -> 125; in 630 until 650 -> 150; in 650 until 660 -> 172; else -> 70 } }
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val hd = HeartDay(today, start, bpm, bpm, bpm, ByteArray(1440), null, 19 * 60 + 30, emptyList())
        val ins = Ins(
            today,
            readiness = Readiness(72, "Normal", emptyList(), today, 14),
            sleepScore = SleepScore(81, emptyList(), today),
            strain = Strain(214, 180, 260),
            load = Load(listOf(300, 320, 280, 310), 310, 302, 1.0264, "Steady", 28),
            debt = Debt(95, 7, 2, emptyList(), 480),
        )
        return UiState(age = 40, restTyped = 60, ins = ins, heartToday = hd)
    }

    @Test fun theDoorGivesTheScoresTheBoundsAndTodaysMinutes() {
        val snap = DoorSnap.of(state(), now, zone)
        assertEquals(listOf("readiness", "sleep_score", "strain", "training_load", "sleep_debt"), snap.scores.map { it.name })
        assertEquals(72.0, snap.scores[0].value, 0.0)
        assertEquals("score_0_100", snap.scores[0].unit)
        assertEquals(today, snap.scores[0].day)
        assertEquals("14 nights", snap.scores[0].basedOn)
        assertEquals(1.03, snap.scores[3].value, 0.0)
        assertEquals("minutes", snap.scores[4].unit)
        // zones for age 40, resting 60: reserve 120, zones start at 50, 60, 70, 80 and 90 % of it
        assertEquals(listOf(120, 132, 144, 156, 168), snap.bounds.map { it.from })
        assertEquals(listOf(131, 143, 155, 167, 180), snap.bounds.map { it.to })
        assertEquals("warm-up", snap.bounds[0].name)
        // today's minutes so far (up to 19:30): 600 at 58 + 510 at 70 below zone 1, 30 in zone 1, 20 in zone 3, 10 in zone 5
        assertEquals(listOf(1110, 30, 0, 20, 0, 10), snap.today.map { it.minutes })
        assertEquals(19 * 60 + 30, snap.today.sumOf { it.minutes })
        // every row fills its path's columns, the last one is when it was written
        for (p in DoorContract.PATHS) for (r in snap.rows(p)) {
            assertEquals(p.path, p.columns.size, r.size)
            assertEquals(now, r.last())
        }
    }

    @Test fun theDoorsFileReadsBackTheSame() {
        val snap = DoorSnap.of(state(), now, zone)
        val back = DoorSnap.parse(snap.text())
        assertEquals(snap, back)
        assertTrue(snap.same(snap.copy(at = now + 60_000)))
        assertFalse(snap.same(snap.copy(scores = snap.scores.drop(1))))
        assertNull(DoorSnap.parse("score\treadiness\t72"))
    }

    @Test fun anOldDayIsNeverHandedOutAsToday() {
        // the heart graph still holds yesterday: no minutes for today; the readiness keeps its own day
        val s = state()
        val old = s.copy(heartToday = s.heartToday?.let { HeartDay(today.minusDays(1), it.startMs, it.bpm, it.lo, it.hi, it.src, null, it.upTo, emptyList()) },
            ins = s.ins?.copy(readiness = Readiness(64, "Normal", emptyList(), today.minusDays(1), 12)))
        val snap = DoorSnap.of(old, now, zone)
        assertTrue(snap.today.isEmpty())
        assertEquals(today.minusDays(1), snap.scores.first { it.name == "readiness" }.day)
        // no zones known: no bounds and no minutes
        val none = DoorSnap.of(UiState(), now, zone)
        assertTrue(none.bounds.isEmpty() && none.today.isEmpty() && none.scores.isEmpty())
    }

    @Test fun theContractNamesEveryPathOnce() {
        assertEquals(listOf("scores", "zones/bounds", "zones/today"), DoorContract.PATHS.map { it.path })
        assertNull(DoorContract.path("zones"))
        assertNull(DoorContract.path(null))
        assertEquals("content://app.small.airlive.doors/zones/today", todayPath.uri)
        val t = DoorContract.text()
        for (p in DoorContract.PATHS) { assertTrue(t.contains(p.uri)); assertTrue(t.contains(p.group.perm)) }
        // one permission per group, all in this app's own name
        assertEquals(2, DoorGroup.entries.map { it.perm }.toSet().size)
        assertTrue(DoorGroup.entries.all { it.perm.startsWith("app.small.airlive.permission.") })
    }

    // ---------------------------------------------------------------- the logs

    @Test fun logLinesRoundTripWithoutBreakingTheFile() {
        val e = DoorLog(now, "org.example.timer", "scores", true, "5 rows\tfrom\nscores")
        val back = DoorLog.parse(e.line())!!
        assertEquals("5 rows from scores", back.why)
        assertEquals(e.copy(why = "5 rows from scores"), back)
        assertNull(DoorLog.parse("not a line"))
        val many = (1..250).map { DoorLog(it.toLong(), "org.example.timer", "scores", true, "1 row") }
        assertEquals(DoorLogs.SHOW, DoorLogs.shown(many).size)
        assertEquals(250L, DoorLogs.shown(many).last().t)
        assertEquals(many, DoorLogs.parse(DoorLogs.text(many.reversed())))
        val ui = DoorsUi().add(Door.BUZZ, DoorLog(1, DoorLogs.COACH, "breath in", true, "Buzzed"))
        assertEquals("Breathing coach", ui.name(DoorLogs.COACH))
        assertEquals("An app Android did not name", ui.name(""))
        assertEquals("Timer", ui.copy(labels = mapOf("org.example.timer" to "Timer")).name("org.example.timer"))
        assertEquals(1, ui.log(Door.BUZZ).size)
    }

    // ---------------------------------------------------------------- Z10

    @Test fun commandsDoWhatTheShortcutsDoAndNothingWhenOff() {
        val p = AutoRules::plan
        assertEquals(AutoRules.OFF, p(AutoCmd.RECORD_START, false, false, false, null, null).words)
        assertEquals(AutoRules.Act.NONE, p(AutoCmd.RECORD_START, false, false, false, null, null).act)
        assertEquals(AutoRules.Act.NONE, p(null, true, false, false, null, null).act)
        assertEquals(AutoRules.Act.START_RECORD, p(AutoCmd.RECORD_START, true, false, false, null, null).act)
        assertEquals(AutoRules.Act.NONE, p(AutoCmd.RECORD_START, true, true, false, null, null).act)
        assertEquals(AutoRules.Act.STOP_RECORD, p(AutoCmd.RECORD_STOP, true, true, false, null, null).act)
        assertEquals(AutoRules.Act.NONE, p(AutoCmd.RECORD_STOP, true, false, false, null, null).act)
        val s = p(AutoCmd.SESSION_START, true, false, false, null, "Desk")
        assertEquals(AutoRules.Act.START_SESSION, s.act)
        assertEquals("Desk", s.tag)
        assertEquals("Session started: Desk", s.words)
        assertEquals(AutoRules.Act.NONE, p(AutoCmd.SESSION_START, true, false, true, "session", null).act)
        val other = p(AutoCmd.SESSION_START, true, false, true, "breathe", null)
        assertEquals(AutoRules.Act.NONE, other.act)
        assertFalse(other.ok)
        assertEquals(AutoRules.Act.STOP_SESSION, p(AutoCmd.SESSION_STOP, true, false, true, "session", null).act)
        // another heart test is never stopped by a session command
        assertEquals(AutoRules.Act.NONE, p(AutoCmd.SESSION_STOP, true, false, true, "breathe", null).act)
    }

    @Test fun commandNamesAndTagsAreSafe() {
        assertEquals(AutoCmd.SESSION_STOP, AutoCmd.of("app.small.airlive.auto.SESSION_STOP"))
        assertNull(AutoCmd.of("app.small.airlive.action.RECORD"))
        assertEquals(4, AutoCmd.entries.map { it.action }.toSet().size)
        assertTrue(AutoCmd.entries.all { it.action.startsWith("app.small.airlive.auto.") })
        assertEquals("Desk work", AutoRules.cleanTag("  Desk;  work\n"))
        assertEquals(24, AutoRules.cleanTag("a".repeat(40))!!.length)
        assertNull(AutoRules.cleanTag(" ;; "))
        assertNull(AutoRules.cleanTag(null))
        assertEquals("am start -a app.small.airlive.auto.RECORD_START -n app.small.airlive/.AutoActivity", AutoRules.shell(AutoCmd.RECORD_START))
    }

    // ---------------------------------------------------------------- Z12

    private val proven = BuzzUi(on = true, last = BuzzOutcome.DONE.words, lastOk = true, lastAt = now - 3_600_000)

    @Test fun theInboxWaitsForTheBandBuzzToPassItsCheck() {
        assertNotNull(BuzzInboxRules.gate(BuzzUi(), false))
        assertNotNull(BuzzInboxRules.gate(BuzzUi(on = true), false))
        assertTrue(BuzzInboxRules.gate(BuzzUi(available = false, unavailable = "No band library"), true)!!.contains("No band library"))
        val off = BuzzInboxRules.gate(BuzzUi(on = false, offReason = "Switched itself off after 2 refusals from the band."), true)!!
        assertTrue(off.contains("after 2 refusals"))
        assertFalse(BuzzInboxRules.proven(BuzzUi(on = true, last = BuzzOutcome.BUSY.words, lastOk = false)))
        assertFalse(BuzzInboxRules.proven(BuzzUi(on = true, last = BuzzOutcome.RESTORED.words, lastOk = true)))
        assertTrue(BuzzInboxRules.proven(proven))
        assertNull(BuzzInboxRules.gate(proven, BuzzInboxRules.proven(proven)))
        // proven once and kept: a later skipped buzz does not close it again
        assertNull(BuzzInboxRules.gate(proven.copy(last = BuzzOutcome.BUSY.words, lastOk = false), true))
    }

    @Test fun oneBandBuzzPerRequestAndNoneWithin20Seconds() {
        val allow = setOf("org.example.timer")
        fun ask(app: String? = "org.example.timer", on: Boolean = true, has: Boolean = true, busy: Boolean = false, last: Long? = null, coach: Boolean = false) =
            BuzzInboxRules.decide(on, BuzzInboxRules.gate(proven, true), app, coach, has, allow, busy, last, now)
        assertNull(ask())
        assertEquals("Refused: the buzz inbox is off", ask(on = false))
        assertNotNull(ask(app = null))
        assertNotNull(ask(has = false))
        assertEquals(DoorRules.NOT_ALLOWED, ask(app = "org.example.other"))
        assertNotNull(ask(busy = true))
        assertEquals("Not buzzed: within 20 s of the last band buzz", ask(last = now - 19_999))
        assertNull(ask(last = now - 20_000))
        // the coach needs no app and no allow list, but keeps the switch, the check and the spacing
        assertNull(ask(app = null, has = false, coach = true))
        assertNotNull(ask(app = null, coach = true, last = now - 5_000))
        assertEquals("Not buzzed: pacing by buzz is off", ask(coach = true, on = false))
        val closed = BuzzInboxRules.decide(true, BuzzInboxRules.gate(BuzzUi(), false), "org.example.timer", false, true, allow, false, null, now)!!
        assertTrue(closed.startsWith("Not buzzed: "))
        assertEquals("Timer done", BuzzInboxRules.cleanWhy("  Timer done\n"))
        assertEquals(BuzzInboxRules.WHY_MAX, BuzzInboxRules.cleanWhy("x".repeat(90))!!.length)
    }

    // ---------------------------------------------------------------- the coach paced by buzz

    @Test fun theCoachBuzzesThePhoneEachPhaseAndTheBandAtMostEvery20Seconds() {
        val phone = ArrayList<Pair<Long, Boolean>>()
        val band = ArrayList<Long>()
        var t = 0L
        val p = CoachPacer(10.0, { phone += t to (it.contentEquals(CoachRules.PHONE_IN)) }) { band += t }
        while (t <= 120_000) { p.at(t); t += 1_000 }
        // 2 minutes at 6 breaths a minute: an in and an out every 10 s, 25 phase starts from 0 to 120 s
        assertEquals(25, phone.size)
        assertEquals(listOf(0L, 10_000L, 20_000L), phone.filter { it.second }.map { it.first }.take(3))
        assertEquals(listOf(5_000L, 15_000L), phone.filter { !it.second }.map { it.first }.take(2))
        // the band: every 3rd breath in (30 s), never two within 20 s
        assertEquals(3, p.every)
        assertEquals(listOf(0L, 30_000L, 60_000L, 90_000L, 120_000L), band)
        assertTrue(band.zipWithNext().all { (a, b) -> b - a >= 20_000 })
        assertEquals(band.size, p.bandAsks)
        // a tick seen twice does nothing twice
        p.at(120_500)
        assertEquals(25, phone.size)
    }

    @Test fun theBandBeatFollowsThePace() {
        assertEquals(3, CoachRules.every(10.0))
        assertEquals(2, CoachRules.every(60.0 / 5.5))
        assertEquals(4, CoachRules.every(6.0))
        assertEquals(2, CoachRules.every(20.0))
        assertEquals(1, CoachRules.every(30.0))
        for (pace in listOf(3.0, 4.5, 5.0, 5.5, 6.0, 6.5, 7.0, 10.0)) {
            val c = 60.0 / pace
            assertTrue("$pace", CoachRules.every(c) * c >= 20.0)
        }
        assertEquals("every 3rd breath in, every 30 seconds", CoachRules.words(6.0))
        assertEquals("every 2nd breath in, every 22 seconds", CoachRules.words(5.5))
    }

    @Test fun theCoachIsAsBeforeWhileItsSwitchIsOff() {
        // the hub's switches are off in a plain test: no pacer, no phone buzz, no band
        val buzzes = ArrayList<LongArray>()
        val env = LabEnv(ui = { UiState(buzz = proven) }, buzz = { buzzes += it })
        assertNull(CoachPace.pacer(env, 10.0))
        val t = BreathTest(env)
        t.start(0L)
        for (k in 1..120) t.onTick(k * 1_000L)
        assertTrue(t.done)
        assertTrue(buzzes.isEmpty())
    }
}
