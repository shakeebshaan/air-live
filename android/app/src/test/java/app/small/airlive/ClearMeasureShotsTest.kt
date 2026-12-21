package app.small.airlive

import android.hardware.Sensor
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.12 fork M renders: Q6 range of motion, Q7 stair power and S7 the walk-to-run session, each before, running and with
 * its result (and when nothing is kept), the plan page, and the rows they add to Phone sensors, Workouts and Record a
 * route; light and dark. Made-up data only.
 */
internal object MeasureSamples {
    val now = Sample.now.toEpochMilli()
    private val zone = ZoneId.systemDefault()
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private const val DAY = 86_400_000L
    private fun dayAt(d: LocalDate, h: Int, m: Int): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val base = CS.ui.copy(bpm = 72, connected = true, hrStaleS = 0)

    /** The line of the sample state's heart zones (where zone 3 starts). */
    val L: Int = WalkToRun.line(base.zones) ?: 143

    fun lab(
        run: LabRun? = null, running: Boolean = false, results: List<LabResult> = emptyList(), kept: List<LabResult> = emptyList(),
        prefs: Map<String, String> = emptyMap(), sensors: Set<Int> = emptySet(), plan: WalkPlan = WalkPlan(), out: OutUi = base.out,
        bpm: Int? = 72, connected: Boolean = true, recording: Boolean = false,
    ): UiState = base.copy(
        bpm = bpm, connected = connected, recording = recording,
        lab = LabUi(run = run, running = running, results = results, justKept = kept, prefs = prefs, sensorTypes = sensors),
        out = out.copy(measure = MeasureUi(ready = true, walk = plan)),
    )

    // ---------------------------------------------------------------- Q6

    private const val ROM_EXTRA = "gravity sensor; start and end each held still 2 s"
    private fun rom(monthsAgo: Long, day: Int, min: Int, key: String, v: Double) =
        LabResult(dayAt(today.minusMonths(monthsAgo).withDayOfMonth(day), 18, min), key, v, ROM_EXTRA)

    /** Five months of ankle angles on both sides, two of shoulder, two of the forward bend. */
    val romResults: List<LabResult> = buildList {
        val left = listOf(31.8, 32.6, 33.9, 34.2, 35.1)
        val right = listOf(29.4, 30.1, 30.8, 32.0, 32.7)
        for (k in 0 until 5) {
            add(rom(5L - k, 3 + k, 10, Rom.key("ankle", "left"), left[k]))
            add(rom(5L - k, 3 + k, 14, Rom.key("ankle", "right"), right[k]))
        }
        add(rom(2, 11, 20, Rom.key("shoulder", "left"), 148.5)); add(rom(2, 11, 24, Rom.key("shoulder", "right"), 151.2))
        add(rom(1, 12, 20, Rom.key("shoulder", "left"), 150.3)); add(rom(1, 12, 24, Rom.key("shoulder", "right"), 152.0))
        add(rom(2, 15, 30, Rom.key("forward", null), 96.4)); add(rom(1, 16, 30, Rom.key("forward", null), 99.0))
    }.sortedBy { it.t }

    private val ankleLeft = mapOf(Rom.PREF_MOVE to "ankle", Rom.PREF_SIDE to "left")
    val romIntro = lab(results = romResults, prefs = ankleLeft)
    /** The forward bend (no side) on a phone with a motion sensor but no gravity sensor. */
    val romForwardNoGravity = lab(results = romResults, prefs = mapOf(Rom.PREF_MOVE to "forward"), sensors = setOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_PRESSURE))
    val romHolding = lab(RomRun(move = "ankle", side = "left", phase = RomPhase.START, held = 1.3), true, romResults, prefs = ankleLeft)
    val romMoving = lab(RomRun(move = "ankle", side = "left", phase = RomPhase.MOVE, tilt = 3.4), true, romResults, prefs = ankleLeft)
    val romEndHold = lab(RomRun(move = "ankle", side = "left", phase = RomPhase.MOVE, moved = true, tilt = 36.2, held = 1.1), true, romResults, prefs = ankleLeft)
    private val romKept = LabResult(now, Rom.key("ankle", "left"), 36.2, ROM_EXTRA)
    val romResult = lab(
        RomRun(move = "ankle", side = "left", phase = RomPhase.DONE, moved = true, tilt = 36.2, angle = 36.2, done = true),
        false, romResults + romKept, listOf(romKept), prefs = ankleLeft,
    )
    val romNothing = lab(
        RomRun(move = "ankle", side = "left", phase = RomPhase.MOVE, moved = true, tilt = 21.7, done = true,
            problem = "No end held still within a minute of the start: nothing kept. Move to your end point and keep still there for 2 seconds."),
        false, romResults, prefs = ankleLeft,
    )
    val sensorsWithAngles = lab(results = romResults)
    val sensorsNoAngles = lab()

    // ---------------------------------------------------------------- Q7

    /** Six earlier climbs of the same made-up stairs (8.4 m) at 72.8 kg; each time worked back from its watts so the numbers agree. */
    private val stairResults: List<LabResult> = listOf(398.0, 405.0, 391.0, 412.0, 409.0, 417.0).mapIndexed { k, w ->
        val secs = 72.8 * Stairs.G * 8.4 / w
        LabResult(now - (6 - k) * 9 * DAY - 3_600_000L, Stairs.KEY, w,
            "height 8.4 m from air pressure; ${String.format(Locale.US, "%.1f", secs)} s; weight 72.8 kg; peak ${158 + k} bpm; drop ${27 + k % 3} bpm")
    }
    private val scaleOut = base.out.copy(scale = ScaleUi(ready = true, weighIns = listOf(ScaleWeighIn(dayAt(today, 7, 20), 72.4, true))))
    val stairIntro = lab(results = stairResults, out = scaleOut)
    /** No air pressure sensor: the typed steps and their height; no band. */
    val stairIntroNoPressure = lab(
        results = stairResults,
        prefs = mapOf(Stairs.PREF_KG to "72.5@${dayAt(today, 9, 0)}", Stairs.PREF_STEPS to "48", Stairs.PREF_CM to "17"),
        sensors = setOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GRAVITY), bpm = null, connected = false,
    )
    val stairCount = lab(StairRun(phase = StairPhase.COUNT, countLeft = 2, kg = 72.4, hPa = 1008.37, band = true, bpm = 88), true, stairResults, out = scaleOut, bpm = 88)
    val stairClimb = lab(StairRun(phase = StairPhase.CLIMB, climbS = 9.6, kg = 72.4, hPa = 1007.62, band = true, bpm = 139), true, stairResults, out = scaleOut, bpm = 139)
    val stairAfter = lab(
        StairRun(phase = StairPhase.AFTER, climbS = 14.2, afterS = 24, afterTotal = 65, kg = 72.4, hPa = 1007.37, band = true, bpm = 154, peak = 163),
        true, stairResults, out = scaleOut, bpm = 154,
    )
    private val watts = Stairs.power(72.4, 8.4, 14.2)!!
    private val stairKept = LabResult(now, Stairs.KEY, watts.roundToInt().toDouble(), "height 8.4 m from air pressure; 14.2 s; weight 72.4 kg; peak 163 bpm; drop 31 bpm")
    val stairResult = lab(
        StairRun(phase = StairPhase.DONE, climbS = 14.2, afterS = 65, kg = 72.4, heightM = 8.4, fromPressure = true, watts = watts,
            band = true, bpm = 132, peak = 163, drop = 31.4, done = true),
        false, stairResults + stairKept, listOf(stairKept), out = scaleOut, bpm = 132,
    )
    val stairTooLow = lab(
        StairRun(phase = StairPhase.DONE, climbS = 6.1, afterS = 2, afterTotal = 2, kg = 72.4, heightM = 2.1, done = true,
            problem = "Too little height to time: 2.1 m climbed, 3 m needed. Climb two or three floors and try again."),
        false, stairResults, out = scaleOut,
    )

    // ---------------------------------------------------------------- S7

    private fun past(daysAgo: Long, week: Int, n: Int, v: WalkVerdict, came: Int, after: Int, dist: Double?): WalkSession {
        val blocks = WalkToRun.week(week)
        val walks = WalkToRun.judged(blocks).mapIndexed { k, i ->
            if (k < came) WalkBack(i, true, 38 + 6 * k, L - 7.0 - k % 3) else WalkBack(i, false, null, L + 2.0 + k % 2)
        }
        return WalkSession(dayAt(today.minusDays(daysAgo), 18, 5), week, n, WalkToRun.total(blocks), v, walks, L, dist, after)
    }

    /** Week 1 passed three times, week 2 with one repeat, then week 3's first session. */
    val plan3 = WalkPlan(
        week = 3, passed = 1,
        sessions = listOf(
            past(22, 1, 1, WalkVerdict.PASS, 8, 1, 2650.0), past(20, 1, 2, WalkVerdict.PASS, 7, 1, null), past(18, 1, 3, WalkVerdict.PASS, 8, 2, 2710.0),
            past(16, 2, 1, WalkVerdict.PASS, 6, 2, 2890.0), past(14, 2, 2, WalkVerdict.PASS, 5, 2, null), past(12, 2, 3, WalkVerdict.REPEAT, 3, 2, 2930.0),
            past(10, 2, 1, WalkVerdict.PASS, 5, 2, 3020.0), past(8, 2, 2, WalkVerdict.PASS, 6, 2, 3060.0), past(6, 2, 3, WalkVerdict.PASS, 6, 3, 3110.0),
            past(3, 3, 1, WalkVerdict.PASS, 5, 3, 3240.0),
        ),
    )
    private val w3 = WalkToRun.week(3)

    /** A made-up heart through a session: up in each run, back down in each walk (but not under the line in [stuck]). */
    private fun heart(blocks: List<WalkBlock>, upTo: Int, stuck: Set<Int>): List<Int> {
        val out = ArrayList<Int>()
        var h = 88.0
        var t = 0
        for ((i, b) in blocks.withIndex()) {
            val target = when {
                i == 0 -> L - 40.0
                b.run -> L + 18.0
                i in stuck -> L + 6.0
                i == blocks.lastIndex -> L - 30.0
                else -> L - 18.0
            }
            val tau = if (b.run) 30.0 else 35.0
            repeat(b.secs) {
                if (t >= upTo) return out
                h += (target - h) / tau
                out += (h + 1.2 * sin(t / 5.0)).roundToInt()
                t++
            }
        }
        return out
    }

    /** [upTo] seconds of week [blocks]' session [n], worked out by the app's own came-back rule. */
    private fun session(blocks: List<WalkBlock>, upTo: Int, n: Int, stuck: Set<Int> = emptySet(), distM: Double? = null, done: Boolean = false): WalkRunRun {
        val hr = heart(blocks, upTo, stuck)
        val reads = hr.mapIndexed { s, b -> s * 1000L to b }
        val walks = WalkToRun.judged(blocks).filter { WalkToRun.startOf(blocks, it) < hr.size }.map { i ->
            val a = WalkToRun.startOf(blocks, i)
            WalkToRun.cameBack(reads, a * 1000L, (a + blocks[i].secs) * 1000L, L, i)
        }
        val at = WalkToRun.at(blocks, upTo)
        val index = if (done) blocks.size else at?.first ?: blocks.size
        val v = if (done) WalkToRun.verdict(walks) else null
        val after = v?.let { WalkToRun.next(plan3, it) }
        return WalkRunRun(
            week = 3, n = n, blocks = blocks, secs = upTo, index = index, left = if (done) 0 else at?.second ?: 0,
            bpm = hr.lastOrNull(), avg15 = hr.takeLast(15).average(), line = L, walks = walks, distM = distM,
            trace = hr.chunked(10).map { it.average() }, call = WalkToRun.callLine(blocks, index),
            verdict = v, weekAfter = after?.week, planDone = after?.done ?: false, done = done,
        )
    }

    /** The week reached, kept after each judged session (as the app keeps "lab.walkrun"). */
    private val planResults = plan3.sessions.filter { it.verdict == WalkVerdict.PASS || it.verdict == WalkVerdict.REPEAT }
        .map { LabResult(it.t, WalkToRun.KEY, it.weekAfter.toDouble(), WalkToRun.why(it)) }
    val walkIntro = lab(results = planResults, plan = plan3)
    val walkIntroNew = lab(plan = WalkPlan())
    /** 18:10 into week 3's second session: the fourth run, 50 s left. */
    private val runBlock = session(w3, 1090, 2, distM = 2310.0)
    val walkRunning = lab(runBlock, true, planResults, plan = plan3, bpm = runBlock.bpm, recording = true)
    /** 19:40 in: the fourth walk, 40 s into it. */
    private val walkBlock = session(w3, 1180, 2, distM = 2480.0)
    val walkWalking = lab(walkBlock, true, planResults, plan = plan3, bpm = walkBlock.bpm, recording = true)
    private val passed = session(w3, WalkToRun.total(w3), 2, stuck = setOf(8), distM = 4180.0, done = true)
    private fun kept(x: WalkRunRun) = WalkSession(now, x.week, x.n, x.secs, x.verdict!!, x.walks, x.line, x.distM, x.weekAfter!!, x.planDone)
    private fun keptLab(x: WalkRunRun) = LabResult(now, WalkToRun.KEY, x.weekAfter!!.toDouble(), WalkToRun.why(kept(x)))
    val walkPassed = lab(passed, false, planResults + keptLab(passed), listOf(keptLab(passed)), plan = WalkToRun.record(plan3, kept(passed)), bpm = passed.bpm)
    private val repeat = session(w3, WalkToRun.total(w3), 2, stuck = setOf(6, 10, 12), done = true)
    val walkRepeat = lab(repeat, false, planResults + keptLab(repeat), listOf(keptLab(repeat)), plan = WalkToRun.record(plan3, kept(repeat)), bpm = repeat.bpm)
    val recordIdle = lab(plan = plan3, recording = true)
}

class ClearMeasureShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun test(st: UiState, id: String) = paparazzi.both(st, tab = 1, stack = listOf("tests", "test:$id"))

    // Q6
    @Test fun romIntro() = test(MeasureSamples.romIntro, "rom")
    @Test fun romIntroForwardNoGravitySensor() = test(MeasureSamples.romForwardNoGravity, "rom")
    @Test fun romHoldingTheStart() = test(MeasureSamples.romHolding, "rom")
    @Test fun romMoving() = test(MeasureSamples.romMoving, "rom")
    @Test fun romHoldingTheEnd() = test(MeasureSamples.romEndHold, "rom")
    @Test fun romResult() = test(MeasureSamples.romResult, "rom")
    @Test fun romNothingKept() = test(MeasureSamples.romNothing, "rom")
    @Test fun romPhoneSensorsSection() = paparazzi.afterAlone(MeasureSamples.sensorsWithAngles, "Phone sensors") { RomSection(it) }
    @Test fun romPhoneSensorsSectionNew() = paparazzi.afterAlone(MeasureSamples.sensorsNoAngles, "Phone sensors") { RomSection(it) }
    // Q7
    @Test fun stairsIntro() = test(MeasureSamples.stairIntro, "stairs")
    @Test fun stairsIntroNoPressureSensor() = test(MeasureSamples.stairIntroNoPressure, "stairs")
    @Test fun stairsCount() = test(MeasureSamples.stairCount, "stairs")
    @Test fun stairsClimbing() = test(MeasureSamples.stairClimb, "stairs")
    @Test fun stairsMinuteAfter() = test(MeasureSamples.stairAfter, "stairs")
    @Test fun stairsResult() = test(MeasureSamples.stairResult, "stairs")
    @Test fun stairsTooLittleHeight() = test(MeasureSamples.stairTooLow, "stairs")
    // S7
    @Test fun walkRunIntro() = test(MeasureSamples.walkIntro, "walkrun")
    @Test fun walkRunIntroFirstWeek() = test(MeasureSamples.walkIntroNew, "walkrun")
    @Test fun walkRunRunning() = test(MeasureSamples.walkRunning, "walkrun")
    @Test fun walkRunWalking() = test(MeasureSamples.walkWalking, "walkrun")
    @Test fun walkRunPassed() = test(MeasureSamples.walkPassed, "walkrun")
    @Test fun walkRunRepeatTheWeek() = test(MeasureSamples.walkRepeat, "walkrun")
    @Test fun walkRunPlan() = paparazzi.both(MeasureSamples.walkIntro, tab = 2, stack = listOf("workouts", X412.ROUTE + "measure/walkrun"))
    @Test fun walkRunWorkoutsSection() = paparazzi.afterAlone(MeasureSamples.walkIntro, "Workouts") { WalkRunSection(it) }
    @Test fun walkRunWorkoutsSectionNew() = paparazzi.afterAlone(MeasureSamples.walkIntroNew, "Workouts") { WalkRunSection(it) }
    @Test fun walkRunRecordRowIdle() = paparazzi.afterAlone(MeasureSamples.recordIdle, "Record a route") { WalkRunRecordRow(it) }
    @Test fun walkRunRecordRowLive() = paparazzi.afterAlone(MeasureSamples.walkRunning, "Record a route") { WalkRunRecordRow(it) }
}
