package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.4 fork G renders: K1 zone keeper, K2 the pursuer, K4 reaction test and K6 pulse surfer (before, running, result),
 * the Games section of Heart tests, K3 weekly challenges on Your week and K5 tilt guard on Your heart in your day.
 * Made-up data only: every trace below is an invented curve fed through the real game logic; app names are invented.
 */

internal object GS {
    private val now = Sample.now.toEpochMilli()
    private const val DAY = 86_400_000L
    private class C(var t: Long)

    /** The sample with a live band and zones (age 35, the band's resting heart rate). */
    val live: UiState = CS.ui.copy(age = 35, connected = true, bpm = 128, hrStaleS = 0)
    private val z: Zones = live.zones ?: Zones(35, 60)

    private fun env(c: C, results: List<LabResult> = emptyList()) = LabEnv(ui = { live }, now = { c.t }, results = { results })

    // K1
    private val band = KeepBand.of(z, 2, 0)
    private fun keepRun(secs: Int, stopEarly: Boolean = false): ZoneKeepTest {
        val t0 = now - secs * 1000L
        val c = C(t0)
        val t = ZoneKeepTest(env(c), band.arg())
        t.start(t0)
        val mid = (band.lo + band.hi) / 2.0
        for (s in 0 until secs) {
            c.t = t0 + s * 1000L + 400
            val drift = if (s in 140 until 165) 9.0 else 0.0
            t.onBpm(c.t, (mid + 4 * sin(s / 13.0) + drift).roundToInt(), emptyList())
            t.onTick(c.t)
        }
        c.t = t0 + secs * 1000L
        t.onTick(c.t)
        if (stopEarly) t.stop(c.t)
        return t
    }
    private val keepOlder = listOf(212.0, 238.0, 251.0, 244.0).mapIndexed { i, v -> LabResult(now - (12 - i * 3) * DAY, GameKeys.ZONE, v, "Zone 2: ${band.words()}; longest streak 1:${30 + i * 5}; 300 s with a reading") }
    val keepBefore = live.copy(lab = LabUi(results = keepOlder))
    val keepRunning = live.copy(lab = LabUi(run = keepRun(186).view(), running = true, results = keepOlder))
    private val keepDone = keepRun(300)
    private val keepKept = keepDone.results()
    val keepResult = live.copy(lab = LabUi(run = keepDone.view(), results = keepOlder + keepKept, justKept = keepKept))
    val keepNoZones = CS.ui.copy(age = null, connected = true, bpm = 128, hrStaleS = 0)

    // K2
    private fun chase(target: String, secs: Int, spm: (Int) -> Int, stopAt: Int? = null): PursuerTest {
        val t0 = now - secs * 1000L
        val c = C(t0)
        val t = PursuerTest(env(c), target)
        t.start(t0)
        var next = t0
        for (s in 1..secs) {
            val end = t0 + s * 1000L
            val rate = spm(s)
            if (rate > 0) while (next <= end) { c.t = next; t.onSensor(PursuerTest.STEP_SENSOR, 0, floatArrayOf(1f)); next += 60_000L / rate } else next = end
            c.t = end
            t.onTick(end)
            if (t.done) break
            if (stopAt != null && s >= stopAt) { t.stop(end); break }
        }
        return t
    }
    private val chaseOlder = listOf(312.0, 401.0, 388.0).mapIndexed { i, v -> LabResult(now - (9 - i * 3) * DAY, GameKeys.PURSUER, v, "target 165 steps a minute; caught at ${TrackMath.clock(v.toLong())}") }
    val chaseBefore = live.copy(lab = LabUi(results = chaseOlder))
    val chaseBeforeCadence = live.copy(lab = LabUi(prefs = mapOf("pursuer.mode" to "cadence"), results = chaseOlder))
    val chaseRunning = live.copy(lab = LabUi(run = chase("cadence:165", 210, { s -> if (s < 120) 172 else 158 }).view(), running = true, results = chaseOlder))
    private val chaseDone = chase("cadence:165", 900, { s -> if (s < 300) 170 else 150 })
    private val chaseKept = chaseDone.results()
    val chaseResult = live.copy(lab = LabUi(run = chaseDone.view(), results = chaseOlder + chaseKept, justKept = chaseKept))

    // K4
    private val reactOlder = listOf(287.0, 271.0, 302.0, 266.0, 279.0, 258.0).mapIndexed { i, v ->
        LabResult(now - (14 - i * 2) * DAY, GameKeys.REACTION, v, "21 taps; 1 early; 0 missed; ${ReactionTest.slept(listOf(372, 455, 341, 480, 418, 462)[i])}; resting ${58 + i % 3} bpm")
    }
    private val sleptUi = live.copy(history = live.history?.copy(sleepMin = 446, restingHr = 57))
    val reactBefore = sleptUi.copy(lab = LabUi(results = reactOlder))
    val reactWaiting = sleptUi.copy(lab = LabUi(run = ReactionRun(t0 = now - 23_000, secs = 23, nextAt = now + 1_200, shown = 7, hits = listOf(281, 264, 297, 255, 270, 262)), running = true, results = reactOlder))
    val reactTap = sleptUi.copy(lab = LabUi(run = ReactionRun(t0 = now - 31_000, secs = 31, nextAt = now - 120, shown = 9, hits = listOf(281, 264, 297, 255, 270, 262, 249, 276), early = 1), running = true, results = reactOlder))
    private val reactKept = LabResult(now - 60_000, GameKeys.REACTION, 254.0, "19 taps; 1 early; 1 missed; ${ReactionTest.slept(446)}; resting 57 bpm")
    val reactResult = sleptUi.copy(lab = LabUi(
        run = ReactionRun(t0 = now - 120_000, secs = 60, hits = listOf(254, 241, 263, 249, 270, 238, 259, 251, 266, 244, 255, 248, 262, 239, 257, 253, 268, 246, 250),
            early = 1, missed = 1, median = 254, sleepMin = 446, restHr = 57, done = true),
        results = reactOlder + reactKept, justKept = listOf(reactKept),
    ))

    // K6
    private fun surf(secs: Int, calmFrom: Int): SurferTest {
        val t0 = now - secs * 1000L
        val c = C(t0)
        val t = SurferTest(env(c))
        t.start(t0)
        for (s in 0 until secs) {
            c.t = t0 + s * 1000L + 300
            val jag = if (s < calmFrom) (if (s % 2 == 0) 1 else -1) else 0
            t.onBpm(c.t, (66 + 3.5 * sin(2 * Math.PI * s / 10.9) + jag).roundToInt(), emptyList())
            t.onTick(c.t)
        }
        c.t = t0 + secs * 1000L
        t.onTick(c.t)
        return t
    }
    private val surfOlder = listOf(58.0, 64.0, 61.0, 69.0).mapIndexed { i, v -> LabResult(now - (8 - i * 2) * DAY, GameKeys.SURFER, v, "average bend ${Fmt.num(SurferTest.BEND_ZERO * (1 - v / 100), 2)} bpm; 5.5 breaths a minute; 118 s with a reading") }
    val surfBefore = live.copy(lab = LabUi(results = surfOlder))
    val surfRunning = live.copy(lab = LabUi(run = surf(74, 30).view(), running = true, results = surfOlder))
    private val surfDone = surf(120, 12)
    private val surfKept = surfDone.results()
    val surfResult = live.copy(lab = LabUi(run = surfDone.view(), results = surfOlder + surfKept, justKept = surfKept))

    val testsWithGames = live.copy(lab = LabUi(results = keepOlder + chaseOlder + reactOlder + surfOlder))

    // K3
    private val mon = LocalDate.of(2026, 11, 30)
    private val plan = WeekPlan(mon, listOf(
        WeekGoal(GoalKind.STEPS, 9500, 4, 3, "Your median day over the last 28 days with steps was 8,840; the goal is 5 % more, rounded up to 500."),
        WeekGoal(GoalKind.ZONE, 160, 1, 171, "Your median week over the last 4 weeks had 145 minutes in zone 2 or above; the goal is 10 % more, rounded up to 10."),
        WeekGoal(GoalKind.BED, 300, 5, 2, "Your median bedtime over the last 27 nights was 23:12; the goal is that time rounded down to the quarter hour."),
    ))
    private val badges = listOf(
        WeekBadge(mon.minusDays(7), listOf(GoalKind.STEPS, GoalKind.ZONE, GoalKind.BED), 3),
        WeekBadge(mon.minusDays(14), listOf(GoalKind.ZONE), 3),
        WeekBadge(mon.minusDays(21), listOf(GoalKind.STEPS, GoalKind.BED), 3),
    )
    val week = CS.ui.copy(out = OutUi(games = GameUi(week = plan, badges = badges, dataDays = 28, ready = true)))
    val weekWaiting = CS.ui.copy(out = OutUi(games = GameUi(dataDays = 9, ready = true)))

    // K5
    private val apps = listOf(TiltApp("org.example.trade", "Example Trade"), TiltApp("org.example.charts", "Example Charts"))
    private fun at(daysAgo: Int, h: Int, m: Int) = Sample.now.atZone(java.time.ZoneId.systemDefault()).toLocalDate().minusDays(daysAgo.toLong())
        .atTime(h, m).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val sessions = listOf(
        TiltSession(apps[0].pkg, apps[0].label, at(0, 15, 2), at(0, 15, 48), 84, 112, 270),
        TiltSession(apps[1].pkg, apps[1].label, at(0, 10, 15), at(0, 10, 39), 76, 91, 140),
        TiltSession(apps[0].pkg, apps[0].label, at(1, 16, 30), at(1, 17, 41), 88, 121, 420),
    )
    val tiltOn = live.copy(out = OutUi(prefs = mapOf("k5.on" to "1"), games = GameUi(
        tiltApps = apps, sessions = sessions, tilt = TiltNow("Example Trade", 98, 74, TiltGuard.usual(74.0, 57)!!.second, 110),
    )))
    val tiltOff = live.copy(out = OutUi(games = GameUi(sessions = sessions)))
    val tiltNoUsage = live.copy(setup = live.setup.copy(snap = live.setup.snap.copy(usage = false)), out = OutUi(prefs = mapOf("k5.on" to "1"), games = GameUi(usage = false)))
    val picker = GameUi(tiltApps = apps.take(1), appChoices = apps + listOf(TiltApp("org.example.mail", "Example Mail"), TiltApp("org.example.notes", "Example Notes")))
}

/** A host screen's own section alone on a detail frame (Your week and Your heart in your day are taller than one render). */
private fun Paparazzi.gAlone(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72))) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearGamesShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun game(id: String) = listOf("tests", "test:$id")

    @Test fun testsWithGames() = paparazzi.both(GS.testsWithGames, tab = 1, stack = listOf("tests"))

    // K1
    @Test fun zoneKeepBefore() = paparazzi.both(GS.keepBefore, tab = 1, stack = game("zonekeep"))
    @Test fun zoneKeepRunning() = paparazzi.both(GS.keepRunning, tab = 1, stack = game("zonekeep"))
    @Test fun zoneKeepResult() = paparazzi.both(GS.keepResult, tab = 1, stack = game("zonekeep"))
    @Test fun zoneKeepNoZones() = paparazzi.both(GS.keepNoZones, tab = 1, stack = game("zonekeep"))

    // K2
    @Test fun pursuerBefore() = paparazzi.both(GS.chaseBefore, tab = 1, stack = game("pursuer"))
    @Test fun pursuerBeforeCadence() = paparazzi.both(GS.chaseBeforeCadence, tab = 1, stack = game("pursuer"))
    @Test fun pursuerRunning() = paparazzi.both(GS.chaseRunning, tab = 1, stack = game("pursuer"))
    @Test fun pursuerResult() = paparazzi.both(GS.chaseResult, tab = 1, stack = game("pursuer"))

    // K4
    @Test fun reactionBefore() = paparazzi.both(GS.reactBefore, tab = 1, stack = game("reaction"))
    @Test fun reactionWait() = paparazzi.both(GS.reactWaiting, tab = 1, stack = game("reaction"))
    @Test fun reactionTap() = paparazzi.both(GS.reactTap, tab = 1, stack = game("reaction"))
    @Test fun reactionResult() = paparazzi.both(GS.reactResult, tab = 1, stack = game("reaction"))

    // K6
    @Test fun surferBefore() = paparazzi.both(GS.surfBefore, tab = 1, stack = game("surfer"))
    @Test fun surferRunning() = paparazzi.both(GS.surfRunning, tab = 1, stack = game("surfer"))
    @Test fun surferResult() = paparazzi.both(GS.surfResult, tab = 1, stack = game("surfer"))

    // K3 alone (below the fold of Your week)
    @Test fun challengesAlone() = paparazzi.gAlone(GS.week, "Your week") { WeeklyChallengesSection(it) }
    @Test fun challengesWaiting() = paparazzi.gAlone(GS.weekWaiting, "Your week") { WeeklyChallengesSection(it) }

    // K5 alone (below the fold of Your heart in your day), and the app picker
    @Test fun tiltGuardOn() = paparazzi.gAlone(GS.tiltOn, "Your heart in your day") { TiltGuardSection(it) }
    @Test fun tiltGuardOff() = paparazzi.gAlone(GS.tiltOff, "Your heart in your day") { TiltGuardSection(it) }
    @Test fun tiltGuardNoUsage() = paparazzi.gAlone(GS.tiltNoUsage, "Your heart in your day") { TiltGuardSection(it) }
    @Test fun tiltAppPicker() = paparazzi.gAlone(GS.tiltOn, "Your heart in your day") { AppPicker(GS.picker) {} }
}

/** The largest text: a running zone keeper, the reaction result, the challenges and the tilt guard at 2x. */
class ClearGamesBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun zoneKeepRunning() = paparazzi.both(GS.keepRunning, tab = 1, stack = listOf("tests", "test:zonekeep"))
    @Test fun reactionResult() = paparazzi.both(GS.reactResult, tab = 1, stack = listOf("tests", "test:reaction"))
    @Test fun challenges() = paparazzi.gAlone(GS.week, "Your week") { WeeklyChallengesSection(it) }
    @Test fun tiltGuard() = paparazzi.gAlone(GS.tiltOn, "Your heart in your day") { TiltGuardSection(it) }
}
