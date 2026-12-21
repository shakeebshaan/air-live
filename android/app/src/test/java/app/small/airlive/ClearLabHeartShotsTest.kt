package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.1 fork A renders: the breathing coach, stand-up test, time to calm, interval trainer, heart pattern, warm-up and
 * cool-down, your real maximum (each before, running and with a result) and A7 calories live. Made-up data only.
 */

internal object HLS {
    private val now = Sample.now.toEpochMilli()
    private const val DAY = 86_400_000L
    private val zone = ZoneId.systemDefault()

    /** One kept result a few days apart, newest last. */
    fun past(key: String, vararg v: Double): List<LabResult> = v.mapIndexed { i, x -> LabResult(now - (v.size - i) * 2 * DAY, key, x, "") }

    fun at(run: LabRun, running: Boolean, results: List<LabResult> = emptyList(), kept: List<LabResult> = emptyList(), prefs: Map<String, String> = emptyMap()): UiState =
        CS.ui.copy(lab = LabUi(run = run, running = running, results = results + kept, justKept = kept, prefs = prefs))

    fun state(results: List<LabResult> = emptyList(), prefs: Map<String, String> = emptyMap()): UiState =
        CS.ui.copy(lab = LabUi(results = results, prefs = prefs))

    private val breathTrace = List(120) { i -> (68 + 0.02 * i + 4.5 * sin(2 * PI * (i + 0.5 - 1.5) / 10)).roundToInt() }
    val breathRunning = BreathRun(secs = 47, bpm = 71, trace = breathTrace.take(47))
    val breathKept = LabResult(now, "lab.breath", 74.0, "swing 9.1 bpm; 118 s with a reading; 6 breaths a minute")
    val breathDone = BreathRun(secs = 120, bpm = 69, trace = breathTrace, score = 74, swing = 9.1, peakS = 4.2, used = 118, done = true)
    val breathPast = past("lab.breath", 58.0, 66.0, 61.0)

    private val lying = List(120) { i -> 61 + (i % 7) / 3 }
    private val standing = List(61) { i -> when { i < 12 -> 62 + i * 27 / 12; i < 30 -> 89 - (i - 12) / 2; else -> 76 } }
    val standLying = StandRun(phase = StandPhase.LYING, left = 54, bpm = 62, trace = lying.take(66))
    val standCall = StandRun(phase = StandPhase.STAND, left = 0, bpm = 62, trace = lying + List(4) { 63 })
    val standUp = StandRun(phase = StandPhase.UP, left = 0, upSecs = 18, bpm = 84, lying = 61.6, peak = 89, peakS = 12,
        trace = lying + List(4) { 63 } + standing.take(18), standAtS = 124)
    val standKept = LabResult(now, "lab.standup", 27.0, "lying 62 bpm; peak 89 bpm 12 s after standing; after 1 min 76 bpm; stand found by the phone")
    val standDone = standUp.copy(upSecs = 60, bpm = 76, after = 76, rise = 27, byPhone = true, trace = lying + List(4) { 63 } + standing, done = true)
    val standPast = past("lab.standup", 19.0, 22.0, 20.0)

    private val today = now - 5 * 3_600_000L
    val calm = past("lab.calm", 64.0, 52.0, 71.0, 58.0) + listOf(
        LabResult(today, "lab.calm", 48.0, "peak 98 bpm from 71 bpm"),
        LabResult(today + 2 * 3_600_000L, "lab.calm", 75.0, "peak 104 bpm from 72 bpm"),
        LabResult(today + 4 * 3_600_000L, "lab.calm", 39.0, "peak 92 bpm from 70 bpm"),
    )

    val intervalRunning = IntervalRun(work = 150, rest = 115, round = 3, phase = IntervalPhase.REST, phaseSecs = 34, secs = 612, bpm = 128, from = 152,
        works = listOf(142, 96, 88), rests = listOf(61, 58))
    val intervalDone = intervalRunning.copy(round = 5, phase = IntervalPhase.WORK, secs = 1104, bpm = 117, works = listOf(142, 96, 88, 91, 84), rests = listOf(61, 58, 55, 63), done = true)
    val intervalKept = LabResult(now, "lab.intervals", 59.0, "4 rounds; work until 150; rest until 115; fastest 55 s")
    val intervalPast = past("lab.intervals", 66.0, 64.0, 62.0)

    private val calmDots = List(80) { i -> (64 + 2 * sin(i / 3.0) + (i % 3)).roundToInt() }
    private val effortDots = List(120) { i -> (92 + i * 0.5 + 2 * sin(i / 2.0)).roundToInt() }
    val patternRunning = PatternRun(secs = 41, bpm = 65, pairs = calmDots.take(41).zipWithNext())
    val patternDone = PatternRun(secs = 120, bpm = 151, pairs = effortDots.zipWithNext(), lo = effortDots.min(), hi = effortDots.max(), done = true)

    val warmWarming = WarmRun(phase = WarmPhase.WARMING, zone = 2, level = 135, coolTo = 70, secs = 214, bpm = 118)
    val warmWorking = WarmRun(phase = WarmPhase.WORKING, zone = 2, level = 135, coolTo = 70, secs = 1290, bpm = 152, warmS = 402, workS = 888)
    val warmCooling = WarmRun(phase = WarmPhase.COOLING, zone = 2, level = 135, coolTo = 70, secs = 1500, bpm = 96, warmS = 402, workS = 1050, coolS = 95, coolFrom = 148)
    val warmDone = warmCooling.copy(bpm = 70, coolS = 251, cooledS = 251, done = true)
    val warmKept = listOf(LabResult(now, "lab.warmup", 402.0, "to 135 bpm (zone 2) from 74 bpm"), LabResult(now, "lab.cooldown", 251.0, "to 70 bpm from 148 bpm"))
    val warmPast = past("lab.warmup", 380.0, 455.0, 420.0) + past("lab.cooldown", 280.0, 240.0, 300.0)

    val realSynced = SyncedMax(RealMax.Peak(181, now - 23 * DAY, true), grainOk = true)
    val realHeld = listOf(LabResult(now - 12 * DAY, RealMax.HELD, 176.0, "held 10 s with the band linked"), LabResult(now - 40 * DAY, RealMax.HELD, 169.0, ""))
    val realKept = past(RealMax.KEY, 174.0, 179.0, 181.0)

    /** A7: 9 minutes since the band's sync (made-up live minutes), weight and sex typed. */
    fun burn(sexKnown: Boolean = true): UiState {
        val sync = CS.ui.history!!.newest!!.toEpochMilli() / 60_000
        val mins = listOf(74, 76, 112, 131, 128, 104, 86, 78).mapIndexed { i, v -> sync + 1 + i to v }
        val prefs = mapOf(LiveBurn.PREF to LiveBurn.format(mins), LiveBurn.PREF_KG to "64") + if (sexKnown) mapOf(LiveBurn.PREF_SEX to "f") else emptyMap()
        return CS.ui.copy(lab = LabUi(prefs = prefs))
    }
}

/** A section in a plain page (for a section that sits low on a long host screen). */
private fun Paparazzi.section(st: UiState, body: @androidx.compose.runtime.Composable () -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark,
                LocalState provides st,
            ) {
                Column(Modifier.fillMaxWidth().background(air.bg).padding(horizontal = 16.dp, vertical = 24.dp)) { body() }
            }
        }
    }
}

/** A21 with the band's synced minutes made up (renders read no files). */
private fun Paparazzi.realMax(st: UiState, synced: SyncedMax?) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark,
                LocalSyncedMax provides synced,
            ) {
                ClearApp(st, noop40, 1, listOf("tests", "test:realmax"), null, null)
            }
        }
    }
}

class ClearLabHeartShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun test(id: String) = listOf("tests", "test:$id")

    @Test fun breatheBefore() = paparazzi.both(HLS.state(HLS.breathPast), 1, test("breathe"))
    @Test fun breatheRunning() = paparazzi.both(HLS.at(HLS.breathRunning, true, HLS.breathPast), 1, test("breathe"))
    @Test fun breatheResult() = paparazzi.both(HLS.at(HLS.breathDone, false, HLS.breathPast, listOf(HLS.breathKept)), 1, test("breathe"))
    @Test fun breatheNoBand() = paparazzi.both(CS.ui.copy(connected = false, bpm = null), 1, test("breathe"))

    @Test fun standLying() = paparazzi.both(HLS.at(HLS.standLying, true), 1, test("standup"))
    @Test fun standCall() = paparazzi.both(HLS.at(HLS.standCall, true), 1, test("standup"))
    @Test fun standUp() = paparazzi.both(HLS.at(HLS.standUp, true), 1, test("standup"))
    @Test fun standResult() = paparazzi.both(HLS.at(HLS.standDone, false, HLS.standPast, listOf(HLS.standKept)), 1, test("standup"))

    @Test fun calm() = paparazzi.both(HLS.state(HLS.calm), 1, test("calm"))
    @Test fun calmEmpty() = paparazzi.both(CS.ui.copy(connected = false, bpm = null), 1, test("calm"))

    @Test fun intervalsBefore() = paparazzi.both(HLS.state(HLS.intervalPast), 1, test("intervals"))
    @Test fun intervalsRunning() = paparazzi.both(HLS.at(HLS.intervalRunning, true), 1, test("intervals"))
    @Test fun intervalsResult() = paparazzi.both(HLS.at(HLS.intervalDone, false, HLS.intervalPast, listOf(HLS.intervalKept)), 1, test("intervals"))

    @Test fun patternRunning() = paparazzi.both(HLS.at(HLS.patternRunning, true), 1, test("pattern"))
    @Test fun patternResult() = paparazzi.both(HLS.at(HLS.patternDone, false), 1, test("pattern"))

    @Test fun warmBefore() = paparazzi.both(HLS.state(HLS.warmPast, mapOf("warmup.zone" to "3")), 1, test("warmup"))
    @Test fun warmNoZones() = paparazzi.both(CS.ui.copy(age = null), 1, test("warmup"))
    @Test fun warmWarming() = paparazzi.both(HLS.at(HLS.warmWarming, true), 1, test("warmup"))
    @Test fun warmWorking() = paparazzi.both(HLS.at(HLS.warmWorking, true), 1, test("warmup"))
    @Test fun warmCooling() = paparazzi.both(HLS.at(HLS.warmCooling, true), 1, test("warmup"))
    @Test fun warmResult() = paparazzi.both(HLS.at(HLS.warmDone, false, HLS.warmPast, HLS.warmKept), 1, test("warmup"))

    @Test fun realMax() = paparazzi.realMax(HLS.state(HLS.realHeld + HLS.realKept, mapOf(RealMax.PREF to "1")), HLS.realSynced)
    @Test fun realMaxTooLow() = paparazzi.realMax(HLS.state(listOf(LabResult(Sample.now.toEpochMilli() - 86_400_000L, RealMax.HELD, 142.0, ""))), SyncedMax(null, grainOk = false))
    @Test fun realMaxNothing() = paparazzi.realMax(HLS.state(), SyncedMax(null, grainOk = true))

    @Test fun caloriesLive() = paparazzi.section(HLS.burn()) { CaloriesLiveSection(HLS.burn()) }
    @Test fun caloriesLiveAsks() = paparazzi.section(HLS.burn(sexKnown = false)) { CaloriesLiveSection(HLS.burn(sexKnown = false)) }
    @Test fun caloriesLiveNoReading() = CS.ui.copy(connected = false, bpm = null, lab = HLS.burn().lab).let { st -> paparazzi.section(st) { CaloriesLiveSection(st) } }

    @Test fun testsList() = paparazzi.both(HLS.state(HLS.breathPast + HLS.standPast + HLS.calm + HLS.intervalPast + HLS.warmPast + HLS.realKept), 1, listOf("tests"))
}

/** The large-text render (2x): the interval trainer's steppers and the real maximum's rows. */
class ClearLabHeartBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun intervalsBefore() = paparazzi.both(HLS.state(HLS.intervalPast), 1, listOf("tests", "test:intervals"))
    @Test fun standResult() = paparazzi.both(HLS.at(HLS.standDone, false, HLS.standPast, listOf(HLS.standKept)), 1, listOf("tests", "test:standup"))
    @Test fun caloriesLiveAsks() = paparazzi.section(HLS.burn(sexKnown = false)) { CaloriesLiveSection(HLS.burn(sexKnown = false)) }
}
