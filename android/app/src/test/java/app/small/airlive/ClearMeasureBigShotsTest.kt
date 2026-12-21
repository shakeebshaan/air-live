package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.12 fork M at 200 % text: the angle's result, the climb with its big button, the session running and passed, the plan page. */
class ClearMeasureBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun romResultBigText() = paparazzi.both(MeasureSamples.romResult, tab = 1, stack = listOf("tests", "test:rom"))
    @Test fun stairsClimbingBigText() = paparazzi.both(MeasureSamples.stairClimb, tab = 1, stack = listOf("tests", "test:stairs"))
    @Test fun stairsResultBigText() = paparazzi.both(MeasureSamples.stairResult, tab = 1, stack = listOf("tests", "test:stairs"))
    @Test fun walkRunRunningBigText() = paparazzi.both(MeasureSamples.walkRunning, tab = 1, stack = listOf("tests", "test:walkrun"))
    @Test fun walkRunPassedBigText() = paparazzi.both(MeasureSamples.walkPassed, tab = 1, stack = listOf("tests", "test:walkrun"))
    @Test fun walkRunPlanBigText() = paparazzi.both(MeasureSamples.walkIntro, tab = 2, stack = listOf("workouts", X412.ROUTE + "measure/walkrun"))
}
