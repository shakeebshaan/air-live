package app.small.airlive

import android.hardware.Sensor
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
import java.time.ZoneId
import kotlin.math.sin

/*
 * 4.1 fork C renders: C9 steady hand, C10 balance, C11 jump and C8 walk quality (before, running, result, nothing kept),
 * C6 stairs and C12 compass live on Phone sensors (and with the sensors or home missing), C14 the sensor lab, and C5 phone
 * against band on Steps. Made-up data only: invented readings, the invented test origin, no real place or device.
 */
internal object TP {
    private const val DAY = 86_400_000L
    private const val H = 3_600_000L
    private const val M = 60_000L
    val now: Long = Sample.now.toEpochMilli()
    private val zone: ZoneId = ZoneId.systemDefault()
    val dayStart: Long = LocalDate.now(sampleClock).atStartOfDay(zone).toInstant().toEpochMilli()

    val kept = listOf(
        LabResult(now - 21 * DAY, "lab.steady", 78.0, "shake 13.0 mg; Fresh"),
        LabResult(now - 14 * DAY, "lab.steady", 71.0, "shake 16.5 mg; Tired"),
        LabResult(now - 8 * DAY, "lab.steady", 84.0, "shake 10.0 mg; Before coffee"),
        LabResult(now - 8 * DAY + H, "lab.steady", 76.0, "shake 14.0 mg; After coffee"),
        LabResult(now - 2 * DAY, "lab.steady", 80.0, "shake 12.0 mg; Fresh"),
        LabResult(now - 12 * DAY, "lab.balance", 74.0, "Left leg; sway 29.0 mg"),
        LabResult(now - 9 * DAY, "lab.balance", 81.0, "Right leg; sway 22.0 mg"),
        LabResult(now - 4 * DAY, "lab.balance", 77.0, "Left leg; sway 26.0 mg; 1 jolts"),
        LabResult(now - 3 * DAY, "lab.balance", 83.0, "Right leg; sway 20.0 mg"),
        LabResult(now - 10 * DAY, "lab.jump", 31.4, "best of 3; 0.51 s in the air"),
        LabResult(now - 6 * DAY, "lab.jump", 33.0, "best of 3; 0.52 s in the air"),
        LabResult(now - 1 * DAY, "lab.jump", 32.2, "best of 2; 0.51 s in the air"),
        LabResult(now - 15 * DAY, "lab.gait", 82.0, "left and right 88 %; 108 steps a minute"),
        LabResult(now - 7 * DAY, "lab.gait", 85.0, "left and right 90 %; 111 steps a minute"),
        LabResult(now - 2 * DAY, "lab.gait", 84.0, "left and right 87 %; 110 steps a minute"),
    )
    val base: UiState = CS.ui.copy(lat = 46.5, lon = 9.5, lab = LabUi(results = kept, prefs = mapOf("steady.tag" to "After coffee", "balance.leg" to "Right")))

    private fun lab(run: LabRun, running: Boolean, justKept: List<LabResult> = emptyList()) =
        base.copy(lab = base.lab.copy(run = run, running = running, results = (kept + justKept).sortedBy { it.t }, justKept = justKept))

    private val shakeTrace = List(96) { i -> 9.0 + 3.0 * sin(i * 0.37) + 2.0 * sin(i * 1.3) }
    val steadyReady = lab(SteadyRun(phase = PhonePhase.READY, left = 2), true)
    val steadyHold = lab(SteadyRun(phase = PhonePhase.GO, left = 6, nowMg = 10.4, trace = shakeTrace, hz = 100), true)
    private val steadyDone = SteadyRun(phase = PhonePhase.DONE, left = 0, trace = shakeTrace + List(54) { i -> 8.0 + 2.5 * sin(i * 0.5) },
        rmsMg = 9.6, score = 85, hz = 100, tag = "After coffee", done = true)
    val steadyResult = lab(steadyDone, false, listOf(LabResult(now, "lab.steady", 85.0, "shake 9.6 mg; After coffee")))
    val steadyStopped = lab(SteadyRun(phase = PhonePhase.DONE, problem = "Stopped before the 15 seconds ended: nothing kept.", done = true), false)

    private val swayTrace = List(140) { i -> 18.0 + 8.0 * sin(i * 0.11) + 4.0 * sin(i * 0.9) }
    val balanceHold = lab(BalanceRun(phase = PhonePhase.GO, left = 16, swayMg = 21.5, trace = swayTrace, jolts = 0, leg = "Right", hz = 100), true)
    val balanceResult = lab(
        BalanceRun(phase = PhonePhase.DONE, swayMg = 19.8, trace = swayTrace + List(160) { i -> 17.0 + 7.0 * sin(i * 0.13) }, jolts = 1, score = 83, leg = "Right", hz = 100, done = true),
        false, listOf(LabResult(now, "lab.balance", 83.0, "Right leg; sway 19.8 mg; 1 jolts")),
    )

    val jumpGo = lab(JumpRun(phase = PhonePhase.GO, left = 7, jumps = listOf(Jump(0.50, JumpTest.cm(0.50)))), true)
    val jumpResult = lab(
        JumpRun(phase = PhonePhase.DONE, jumps = listOf(Jump(0.50, JumpTest.cm(0.50)), Jump(0.53, JumpTest.cm(0.53)), Jump(0.49, JumpTest.cm(0.49))),
            unclear = 1, note = "A movement that did not look like a clean jump was left out.", done = true),
        false, listOf(LabResult(now, "lab.jump", 34.4, "best of 3; 0.53 s in the air")),
    )
    val jumpNone = lab(JumpRun(phase = PhonePhase.DONE, problem = "No clean jump found. Phone in a front trouser pocket, jump straight up, land on both feet.", done = true), false)

    val gaitGo = lab(GaitRun(phase = PhonePhase.GO, left = 38, steps = 41, spm = 112, walkS = 22), true)
    val gaitResult = lab(
        GaitRun(phase = PhonePhase.DONE, steps = 110, spm = 110, evenness = 86, symmetry = 91, ad1 = 0.78, ad2 = 0.86, strideS = 1.09, walkS = 60, done = true),
        false, listOf(LabResult(now, "lab.gait", 86.0, "left and right 91 %; 110 steps a minute")),
    )
    val gaitNoSym = lab(
        GaitRun(phase = PhonePhase.DONE, steps = 0, spm = 104, spmFromMotion = true, evenness = 79, symmetry = null, ad1 = 0.08, ad2 = 0.79, strideS = 1.15, walkS = 60, done = true),
        false, listOf(LabResult(now, "lab.gait", 79.0, "104 steps a minute")),
    )
    val gaitProblem = lab(GaitRun(phase = PhonePhase.DONE, problem = "Your steps were not steady enough to measure: walk a straight, level path for the whole minute.", done = true), false)

    // ---- Phone sensors: stairs, compass, sensor lab

    val home: UiState = base.copy(trail = base.trail.copy(named = listOf(Place(1, 46.512, 9.482, PlaceKind.HOME))))
    val stairs = StairsUi(
        altM = 7.2, up = 2, down = 0, lifts = 1, hPa = 1004.6, moving = 1, since = now - 10 * M,
        floors = listOf(StairFloor(now - 130_000, true, 92, 101), StairFloor(now - 60_000, true, 101, 109)),
    )
    private val sats = listOf(
        Sat(1, 3, 40f, 62f, 38f, true), Sat(1, 8, 120f, 35f, 33f, true), Sat(1, 14, 250f, 18f, 24f, false), Sat(6, 5, 300f, 55f, 41f, true),
        Sat(6, 11, 80f, 22f, 29f, true), Sat(3, 7, 190f, 48f, 35f, true), Sat(5, 21, 10f, 70f, 40f, true), Sat(3, 15, 330f, 12f, 19f, false),
    )
    val satsState: UiState = base.copy(trail = base.trail.copy(sats = sats), accuracyM = 4f)
    private fun wave(n: Int, base: Double, amp: Double, f: Double) = List(n) { base + amp * sin(it * f) + amp * 0.3 * sin(it * f * 3.1) }
    val sample = PhoneSample(
        stairs = stairs, heading = 312.0,
        values = mapOf(
            Sensor.TYPE_ACCELEROMETER to floatArrayOf(0.21f, 0.35f, 9.78f),
            Sensor.TYPE_LINEAR_ACCELERATION to floatArrayOf(0.02f, 0.05f, 0.01f),
            Sensor.TYPE_GRAVITY to floatArrayOf(0.2f, 0.33f, 9.80f),
            Sensor.TYPE_GYROSCOPE to floatArrayOf(0.01f, -0.02f, 0.005f),
            Sensor.TYPE_ROTATION_VECTOR to floatArrayOf(0.02f, -0.01f, -0.41f, 0.91f),
            Sensor.TYPE_MAGNETIC_FIELD to floatArrayOf(12.1f, -30.4f, -28.9f),
            Sensor.TYPE_PRESSURE to floatArrayOf(1004.6f),
            Sensor.TYPE_LIGHT to floatArrayOf(320f),
            Sensor.TYPE_PROXIMITY to floatArrayOf(5f),
        ),
        hist = mapOf(
            Sensor.TYPE_ACCELEROMETER to wave(40, 9.8, 0.2, 0.7),
            Sensor.TYPE_LINEAR_ACCELERATION to wave(40, 0.15, 0.1, 0.9),
            Sensor.TYPE_GRAVITY to wave(40, 9.8, 0.01, 0.2),
            Sensor.TYPE_GYROSCOPE to wave(40, 0.05, 0.04, 0.5),
            Sensor.TYPE_ROTATION_VECTOR to wave(40, 310.0, 4.0, 0.3),
            Sensor.TYPE_MAGNETIC_FIELD to wave(40, 43.0, 1.5, 0.4),
            Sensor.TYPE_PRESSURE to wave(40, 1004.6, 0.05, 0.2),
            Sensor.TYPE_LIGHT to wave(40, 320.0, 40.0, 0.6),
            Sensor.TYPE_PROXIMITY to List(40) { if (it in 12..18) 0.0 else 5.0 },
        ),
        sensors = listOf(
            Sensor.TYPE_ACCELEROMETER to "Motion sensor A", Sensor.TYPE_LINEAR_ACCELERATION to "Linear motion", Sensor.TYPE_GRAVITY to "Gravity",
            Sensor.TYPE_GYROSCOPE to "Gyro sensor A", Sensor.TYPE_ROTATION_VECTOR to "Rotation vector", Sensor.TYPE_GAME_ROTATION_VECTOR to "Game rotation vector",
            Sensor.TYPE_MAGNETIC_FIELD to "Magnetic sensor A", Sensor.TYPE_PRESSURE to "Pressure sensor A", Sensor.TYPE_LIGHT to "Light sensor A",
            Sensor.TYPE_PROXIMITY to "Proximity sensor A", Sensor.TYPE_STEP_COUNTER to "Step counter", Sensor.TYPE_STEP_DETECTOR to "Step detector",
            Sensor.TYPE_SIGNIFICANT_MOTION to "Significant motion",
        ),
        battery = BatteryNow(71, false, 31.4, 3.92), signal = 3,
    )
    /** A phone with only an accelerometer: no barometer, no compass. */
    val bare: UiState = base.copy(lab = base.lab.copy(sensorTypes = setOf(Sensor.TYPE_ACCELEROMETER)))
    /** No location fix and no home known. */
    val noHome: UiState = base.copy(lat = null, lon = null, trail = base.trail.copy(named = emptyList(), places = emptyList()))

    // ---- C5 phone against band: a made-up day to 19:30, the band synced to 19:00

    private val blockSteps: (Int) -> Int = { h ->
        when (h) {
            in 0..6 -> 0; 7 -> 40; 8 -> 450; in 9..11 -> 60; 12 -> 300; in 13..14 -> 50; 15 -> 0; 16 -> 50; 17 -> 500; else -> 80
        }
    }
    private val bins = List(117) { blockSteps(it / 6) }
    /** Heart readings every minute but 15:00-16:00 (the band off the wrist), synced to 19:00. */
    private val hrMin = List(19 * 60) { m -> if (m / 60 == 15) null else 64 + (m % 13) }
    val counter: List<CounterSample> = run {
        val out = ArrayList<CounterSample>()
        var c = 52_000L
        fun open(from: Int, to: Int, perMin: (Int) -> Int) {
            for (m in from..to) { if (m > from) c += perMin(m / 60); out += CounterSample(dayStart + m * M, c) }
        }
        open(8 * 60, 9 * 60) { 44 } // walking with the phone: about the band's 2,700
        c += 900 // closed 09:00-12:00
        open(12 * 60, 13 * 60) { 0 } // the phone on the desk while the band walked
        c += 450 // closed 13:00-15:00
        open(15 * 60, 16 * 60) { 7 } // the band off the wrist, the phone counting
        c += 2_950 // closed 16:00-18:00
        open(18 * 60, 19 * 60 + 30) { 8 }
        out
    }
    val steps: UiState = CS.hist("steps").let { st ->
        st.copy(history = st.history?.copy(stepBins = bins, hrMin = hrMin, stepsNewest = java.time.Instant.ofEpochMilli(dayStart + 19 * H)))
    }
}

/** A screen with the made-up live phone readings (stairs, compass, sensor lab, the phone's step counter). */
private fun Paparazzi.phone(st: UiState, tab: Int, stack: List<String>, sample: PhoneSample? = TP.sample) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalPhoneSample provides sample,
            ) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
}

/** A host screen's own sections alone on a detail frame (Steps and Phone sensors are taller than one render). */
private fun Paparazzi.alone(st: UiState, title: String, sample: PhoneSample?, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalPhoneSample provides sample, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearLabPhoneShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val tests = listOf("tests")
    private val sensors = listOf("sensors")

    // C9 steady hand
    @Test fun steadyBefore() = paparazzi.both(TP.base, tab = 1, stack = tests + "test:steady")
    @Test fun steadyReady() = paparazzi.both(TP.steadyReady, tab = 1, stack = tests + "test:steady")
    @Test fun steadyHolding() = paparazzi.both(TP.steadyHold, tab = 1, stack = tests + "test:steady")
    @Test fun steadyResult() = paparazzi.both(TP.steadyResult, tab = 1, stack = tests + "test:steady")
    @Test fun steadyStopped() = paparazzi.both(TP.steadyStopped, tab = 1, stack = tests + "test:steady")
    @Test fun steadyNoSensor() = paparazzi.both(TP.bare.copy(lab = TP.bare.lab.copy(sensorTypes = setOf(Sensor.TYPE_LIGHT))), tab = 1, stack = tests + "test:steady")

    // C10 balance
    @Test fun balanceBefore() = paparazzi.both(TP.base, tab = 1, stack = tests + "test:balance")
    @Test fun balanceHolding() = paparazzi.both(TP.balanceHold, tab = 1, stack = tests + "test:balance")
    @Test fun balanceResult() = paparazzi.both(TP.balanceResult, tab = 1, stack = tests + "test:balance")

    // C11 jump
    @Test fun jumpBefore() = paparazzi.both(TP.base, tab = 1, stack = tests + "test:jump")
    @Test fun jumpJumping() = paparazzi.both(TP.jumpGo, tab = 1, stack = tests + "test:jump")
    @Test fun jumpResult() = paparazzi.both(TP.jumpResult, tab = 1, stack = tests + "test:jump")
    @Test fun jumpNone() = paparazzi.both(TP.jumpNone, tab = 1, stack = tests + "test:jump")

    // C8 walk quality
    @Test fun gaitBefore() = paparazzi.both(TP.base, tab = 2, stack = sensors + "test:gait")
    @Test fun gaitWalking() = paparazzi.both(TP.gaitGo, tab = 2, stack = sensors + "test:gait")
    @Test fun gaitResult() = paparazzi.both(TP.gaitResult, tab = 2, stack = sensors + "test:gait")
    @Test fun gaitNoSymmetry() = paparazzi.both(TP.gaitNoSym, tab = 2, stack = sensors + "test:gait")
    @Test fun gaitNothingKept() = paparazzi.both(TP.gaitProblem, tab = 2, stack = sensors + "test:gait")

    // C6 stairs, C12 compass, the rows to C8 and C14 on Phone sensors
    @Test fun phoneSensorsLive() = paparazzi.phone(TP.home, 2, sensors)
    @Test fun phoneSensorsWaiting() = paparazzi.phone(TP.home, 2, sensors, sample = null)
    @Test fun phoneSensorsNoHome() = paparazzi.phone(TP.noHome, 2, sensors)
    @Test fun phoneSensorsBare() = paparazzi.phone(TP.bare, 2, sensors)

    // C14 sensor lab
    @Test fun sensorLab() = paparazzi.phone(TP.satsState, 2, sensors + "test:sensorlab")
    @Test fun sensorLabWaiting() = paparazzi.phone(TP.base, 2, sensors + "test:sensorlab", sample = PhoneSample(sensors = TP.sample.sensors))

    @Test fun phoneSensorsSections() = paparazzi.alone(TP.home, "Phone sensors", TP.sample) { PhoneSensorsMore(it) }

    // C5 phone against band (its section of Steps, alone)
    @Test fun stepsPhoneAgainstBand() = paparazzi.alone(TP.steps, "Steps", PhoneSample(counter = TP.counter)) { PhoneVsBandSection(it) }
    @Test fun stepsPhoneNotRead() = paparazzi.alone(TP.steps, "Steps", PhoneSample(counter = emptyList())) { PhoneVsBandSection(it) }
    @Test fun stepsPhoneNoBandYet() = paparazzi.alone(TP.steps.copy(history = TP.steps.history?.copy(stepBins = emptyList())), "Steps", PhoneSample(counter = TP.counter)) { PhoneVsBandSection(it) }
}

/** Large text (2x): the screens with the most words. */
class ClearLabPhoneBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun steadyResultBigText() = paparazzi.both(TP.steadyResult, tab = 1, stack = listOf("tests", "test:steady"))
    @Test fun phoneSensorsBigText() = paparazzi.phone(TP.home, 2, listOf("sensors"))
}
