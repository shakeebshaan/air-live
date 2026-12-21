package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.4 fork SENSE renders: the step metronome, bed motion, where the phone is, indoor pace and shake to mark in their
 * states, the band sheet, and the 3-minute step test and flip to start screens before, during and after; light and dark,
 * two at 200 % text. Made-up data only: invented heart rates, steps and tosses.
 */
internal object SS {
    val now = Sample.now.toEpochMilli()
    private const val MIN = 60_000L

    val runs = listOf(
        MetroRun(now - 9 * 86_400_000L, 160, 158, 0.94, 6),
        MetroRun(now - 5 * 86_400_000L, 170, 168, 0.86, 8),
        MetroRun(now - 2 * 86_400_000L, 180, 177, 0.89, 5),
    )

    /** A night of tosses lined up with the sample band night: clusters where the band says awake, a few singles. */
    val night: BedNight = run {
        val start = Sample.history.sleepStart!!.toEpochMilli() - 8 * MIN
        val awake = Sample.history.stages.filter { it.kind == Kind.AWAKE }.map { ((it.start.toEpochMilli() - start) / MIN).toInt() until ((it.end.toEpochMilli() - start) / MIN).toInt() }
        val n = 495
        BedNight(start, start + n * MIN, IntArray(n) { m ->
            when {
                awake.any { m in it } && m % 2 == 0 -> 1
                m % 41 == 7 -> 1
                m in 60..64 && m % 2 == 1 -> 1
                else -> 0
            }
        })
    }

    fun ui(sense: SenseUi, prefs: Map<String, String> = emptyMap()): UiState =
        CS.ui.copy(bpm = 132, connected = true, hrStaleS = 0, out = OutUi(prefs = prefs, sense = sense))

    val metroOff = ui(SenseUi(metro = MetroUi(target = 165, runs = runs)))
    val metroOn = ui(SenseUi(metro = MetroUi(on = true, target = 170, since = now - 7 * MIN, cadence = 166, beatsPerStep = 0.80, steps = 1_164, runs = runs)))
    val bedOn = ui(SenseUi(bed = BedUi(on = true, since = now - 40 * MIN, tosses = 6, nights = listOf(night))))
    val bedNight = ui(SenseUi(bed = BedUi(nights = listOf(night))))
    val bedNone = ui(SenseUi())
    val placePocket = ui(SenseUi(place = PhoneSpot.POCKET, placeAt = now))
    val placeDesk = ui(SenseUi(place = PhoneSpot.DESK, placeAt = now, placeMissing = listOf("light")))
    val paceNew = ui(SenseUi(pace = PaceUi()))
    val paceCal = ui(SenseUi(pace = PaceUi(strideM = 0.71, strideFrom = "profile", calibrating = true, calM = 212.0, calSteps = 288, calAcc = 6f)))
    val paceIndoor = ui(SenseUi(pace = PaceUi(strideM = 0.74, strideFrom = "calibrated", strideAt = now - 3 * 86_400_000L, indoor = true, since = now - 14 * MIN, steps = 1_130, cadence = 112)))
    val markOff = ui(SenseUi())
    val markOn = ui(SenseUi(mark = MarkUi(lastAt = now - 2 * MIN, today = 3, how = "shake")), mapOf(SenseKeys.SHAKE to "1", SenseKeys.VOLUME to "1"))

    /** The step test's heart rate: stepping then the minute after. */
    val stepLine: List<Int> = List(240) { s -> if (s < 180) (98 + s * 0.24 + 3 * sin(s / 9.0)).roundToInt() else (141 - (s - 180) * 0.45).roundToInt() }

    private fun lab(run: LabRun?, running: Boolean, results: List<LabResult> = emptyList(), kept: List<LabResult> = emptyList(), prefs: Map<String, String> = emptyMap()) =
        CS.ui.copy(bpm = 132, connected = true, hrStaleS = 0, lab = LabUi(run = run, running = running, results = results, justKept = kept, prefs = prefs))

    private val oldStep = LabResult(now - 31 * 86_400_000L, "lab.stepTest", 120.0, "highest while stepping 146 bpm; 30 cm step; 96 beats a minute")
    private val newStep = LabResult(now, "lab.stepTest", 115.0, "highest while stepping 141 bpm; 30 cm step; 96 beats a minute")
    val stepIntro = lab(null, false, listOf(oldStep))
    val stepLive = lab(StepRun(phase = StepPhase.STEP, left = 74, bpm = 132, peak = 134, line = stepLine.take(106)), true, listOf(oldStep))
    val stepDone = lab(StepRun(phase = StepPhase.DONE, left = 0, peak = 141, score = 115, covered = 60, line = stepLine), false, listOf(oldStep, newStep), listOf(newStep))
    val stepFail = lab(StepRun(phase = StepPhase.DONE, covered = 22, line = stepLine.take(200), problem = "The band sent its heart rate for only 22 seconds of the minute after: nothing kept. Keep the band snug and try again."), false, listOf(oldStep))

    private val flipKept = LabResult(now, "lab.flip", 6.2, "breathing 6 a minute; heart 78 to 66 bpm")
    val flipIntro = lab(null, false, listOf(LabResult(now - 86_400_000L, "lab.flip", 4.0, "quiet sit")))
    val flipWait = lab(FlipRun(phase = FlipPhase.WAITING), true)
    val flipRunning = lab(FlipRun(phase = FlipPhase.RUNNING, seconds = 254), true)
    val flipDone = lab(FlipRun(phase = FlipPhase.DONE, seconds = 372, bpmStart = 78, bpmEnd = 66), false, listOf(flipKept), listOf(flipKept))
}

@Composable
private fun SenseFrame(st: UiState, dark: Boolean, content: @Composable () -> Unit) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
            Box(Modifier.fillMaxSize().background(air.bg).padding(horizontal = 16.dp)) { Column { content() } }
        }
    }
}

class ClearSenseShotsTest {
    @get:Rule val paparazzi: Paparazzi = clearPaparazzi(tall = true)

    private fun section(st: UiState, body: @Composable (UiState) -> Unit) {
        for (dark in listOf(false, true)) paparazzi.snapshot(if (dark) "dark" else "light") { SenseFrame(st, dark) { body(st) } }
    }

    // C15
    @Test fun metronomeOff() = section(SS.metroOff) { StepMetronomeSection(it) }
    @Test fun metronomeOn() = section(SS.metroOn) { StepMetronomeSection(it) }
    // C16
    @Test fun bedCounting() = section(SS.bedOn) { BedMotionSection(it) }
    @Test fun bedNightUnderStages() = section(SS.bedNight) { BedMotionSection(it) }
    @Test fun bedNothingYet() = section(SS.bedNone) { BedMotionSection(it) }
    // C18
    @Test fun placePocket() = section(SS.placePocket) { PhonePlaceSection(it) }
    @Test fun placeDeskRepPaused() = section(SS.placeDesk) { PhonePlaceSection(it); RepPlaceNote(it, Counting.MOTION) }
    @Test fun bandSheetWithPlace() = paparazzi.both(SS.placePocket, sheet = "band")
    // C19
    @Test fun paceNotLearnt() = section(SS.paceNew) { IndoorPaceSection(it) }
    @Test fun paceStrideWalk() = section(SS.paceCal) { IndoorPaceSection(it) }
    @Test fun paceIndoor() = section(SS.paceIndoor) { IndoorPaceSection(it) }
    // C20
    @Test fun markOff() = section(SS.markOff) { ShakeMarkSection(it) }
    @Test fun markOnWithLast() = section(SS.markOn) { ShakeMarkSection(it) }
    // C17
    @Test fun stepTestIntro() = paparazzi.both(SS.stepIntro, tab = 1, stack = listOf("tests", "test:steptest"))
    @Test fun stepTestStepping() = paparazzi.both(SS.stepLive, tab = 1, stack = listOf("tests", "test:steptest"))
    @Test fun stepTestResult() = paparazzi.both(SS.stepDone, tab = 1, stack = listOf("tests", "test:steptest"))
    @Test fun stepTestTooFewReadings() = paparazzi.both(SS.stepFail, tab = 1, stack = listOf("tests", "test:steptest"))
    // C21
    @Test fun flipIntro() = paparazzi.both(SS.flipIntro, tab = 1, stack = listOf("tests", "test:flip"))
    @Test fun flipWaiting() = paparazzi.both(SS.flipWait, tab = 1, stack = listOf("tests", "test:flip"))
    @Test fun flipRunning() = paparazzi.both(SS.flipRunning, tab = 1, stack = listOf("tests", "test:flip"))
    @Test fun flipResult() = paparazzi.both(SS.flipDone, tab = 1, stack = listOf("tests", "test:flip"))
}

class ClearSenseLargeShotsTest {
    @get:Rule val paparazzi: Paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun metronomeOnLargeText() {
        for (dark in listOf(false, true)) paparazzi.snapshot(if (dark) "dark" else "light") { SenseFrame(SS.metroOn, dark) { StepMetronomeSection(SS.metroOn) } }
    }

    @Test fun stepTestResultLargeText() = paparazzi.both(SS.stepDone, tab = 1, stack = listOf("tests", "test:steptest"))
}
