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
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.9 fork B renders: P15 wind-down exercises (Last night's section, the test screen before, while it runs, quiet, kept,
 * no level), P16 wake missions and P18 wake proof (Sleep debt's sections, the wake window while a mission holds Stop, the
 * alarm screen) and the log screen. Made-up values only.
 */
private val now = Sample.now.toEpochMilli()
private const val MIN = 60_000L
private const val DAY = 86_400_000L

internal object BedSamples {
    private fun wind(way: WindWay, min: Double, daysAgo: Int) = LabResult(now - daysAgo * DAY - 3 * 3_600_000L, WindDown.KEY, min, "${way.label}; sleeping level 58 bpm")

    val results = listOf(
        wind(WindWay.WORDS, 19.0, 12), wind(WindWay.BREATH, 15.0, 11), wind(WindWay.WORDS, 23.0, 10), wind(WindWay.BREATH, 12.0, 9),
        wind(WindWay.SCAN, 17.0, 8), wind(WindWay.WORDS, 16.0, 7), wind(WindWay.BREATH, 13.0, 5), wind(WindWay.BREATH, 18.0, 3),
    )
    fun mins(n: Int) = List(n) { k -> (71 - 15 * (1 - exp(-k / 6.0)) + 1.4 * sin(k / 2.1)).roundToInt() }

    val rest: UiState = CS.ui.copy(history = CS.ui.history?.copy(restingHr = 58))
    val before = rest.copy(lab = LabUi(results = results, prefs = mapOf(BedsideKeys.WAY to WindWay.BREATH.id, BedsideKeys.VOICE to "1")))
    val breathing = rest.copy(lab = LabUi(
        run = WindDownRun(way = WindWay.BREATH, voice = true, elapsedS = 6 * 60 + 25, level = 58, bpm = 63, mins = mins(6), roll = 64,
            cue = WindDown.cue(WindWay.BREATH, (6 * 60 + 25) * 1000L, 1)),
        running = true, results = results,
    ))
    val words = rest.copy(lab = LabUi(
        run = WindDownRun(way = WindWay.WORDS, elapsedS = 4 * 60 + 12, level = 58, bpm = 66, mins = mins(4), cue = WindDown.cue(WindWay.WORDS, 252_000, 5)),
        running = true, results = results,
    ))
    val quiet = rest.copy(lab = LabUi(
        run = WindDownRun(way = WindWay.SCAN, elapsedS = 15 * 60 + 3, level = 58, bpm = 57, mins = mins(15), roll = 58, settled = 13, quietAt = 13),
        running = true, results = results,
    ))
    private val kept = LabResult(now - 30 * MIN, WindDown.KEY, 13.0, "4-7-8 breathing; sleeping level 58 bpm")
    val result = rest.copy(lab = LabUi(
        run = WindDownRun(way = WindWay.BREATH, elapsedS = 23 * 60, level = 58, bpm = 55, mins = mins(23), roll = 57, settled = 13, confirmed = true, quietAt = 13, ended = true),
        results = results + kept, justKept = listOf(kept),
    ))
    val noLevel: UiState = CS.ui.copy(history = CS.ui.history?.copy(restingHr = null, trends = CS.ui.history!!.trends - Kind.RESTING_HR))

    // P16 / P18
    private val logs = listOf(
        MissionLog(now - 6 * DAY - 12 * 3_600_000L, Mission.STEPS, 48, "done"),
        MissionLog(now - 5 * DAY - 12 * 3_600_000L, Mission.STEPS, 600, "plain"),
        MissionLog(now - 3 * DAY - 12 * 3_600_000L, Mission.SQUATS, 74, "done"),
        MissionLog(now - 2 * DAY - 12 * 3_600_000L, Mission.STEPS, 39, "done"),
        MissionLog(now - DAY - 12 * 3_600_000L, Mission.STEPS, 9, "tap"),
    )
    private val proofs = listOf(ProofLog(now - 5 * DAY - 12 * 3_600_000L + 14 * MIN, 54, 312), ProofLog(now - DAY - 12 * 3_600_000L + 8 * MIN, 55, 301))
    private val armed = WakeUi(now + 11 * 60 * MIN, now + 11 * 60 * MIN + 30 * MIN, base = 54)

    fun out(prefs: Map<String, String>, ping: PingUi = PingUi(sdk = 36, wake = armed), bedside: BedsideUi = BedsideUi(ready = true, missions = logs, proofs = proofs)) =
        CS.ui.copy(out = OutUi(prefs = prefs, ping = ping, bedside = bedside))

    val steps = out(mapOf(BedsideKeys.MISSION to "steps", BedsideKeys.PROOF to "1"))
    val tapOnly = out(emptyMap(), PingUi(sdk = 36), BedsideUi(ready = true))
    val noDetector = out(mapOf(BedsideKeys.MISSION to "steps")).copy(hasStepSensor = false)
    val notAllowed = out(mapOf(BedsideKeys.MISSION to "steps")).copy(stepsAllowed = false)
    val watching = out(
        mapOf(BedsideKeys.MISSION to "squats", BedsideKeys.PROOF to "1"), PingUi(sdk = 36),
        BedsideUi(ready = true, missions = logs, proofs = proofs, proof = ProofUi(now - 3 * MIN, 54, "live", avg = 56, stillSince = now - 2 * MIN, rings = 1)),
    )
    /** The proof watching on a first morning (no logs yet), for the large-text render. */
    val watchingFirst = out(
        mapOf(BedsideKeys.PROOF to "1"), PingUi(sdk = 36),
        BedsideUi(ready = true, proof = ProofUi(now - 3 * MIN, 54, "live", avg = 56, stillSince = now - 2 * MIN)),
    )
    val noBeat = out(
        mapOf(BedsideKeys.PROOF to "1"), PingUi(sdk = 36),
        BedsideUi(ready = true, proofs = proofs, proof = ProofUi(now - 6 * MIN, 61, "rest", state = ProofState.NO_BEAT)),
    )
    val noLevelNote = out(mapOf(BedsideKeys.PROOF to "1"), PingUi(sdk = 36), BedsideUi(ready = true, proofNote = "No sleeping level (no live heart rate overnight and no resting heart rate from the band), so the wake proof did not start."))
    val pending = MissionUi(Mission.STEPS, 12, now - 2 * MIN)
    val ringingWithMission = out(
        mapOf(BedsideKeys.MISSION to "steps"),
        PingUi(sdk = 36, wake = WakeUi(now - 25 * MIN, now + 5 * MIN, ringing = WakeWhy.LIGHT, lightAt = now - 2 * MIN, base = 54)),
        BedsideUi(ready = true, mission = pending),
    )
    val log = out(emptyMap(), PingUi(sdk = 36), BedsideUi(ready = true, missions = logs, proofs = proofs))
    val logEmpty = out(emptyMap(), PingUi(sdk = 36), BedsideUi(ready = true))
}

/** A section alone on a detail frame. */
internal fun Paparazzi.bedShot(name: String, dark: Boolean, st: UiState, title: String, body: @Composable (UiState) -> Unit) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
            Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
        }
    }
}

internal fun Paparazzi.bedBoth(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    bedShot("light", false, st, title, body)
    bedShot("dark", true, st, title, body)
}

/** The alarm screen with a mission's state. */
internal fun Paparazzi.alarmShot(name: String, dark: Boolean, w: WakeUi, m: MissionUi?) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark) { AlarmScreen(w, now, {}, {}, live = false, mission = m) }
    }
}

class ClearBedsideShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val wind = listOf("night", "test:winddown")

    // P15
    @Test fun windDownSection() = paparazzi.bedBoth(BedSamples.before, "Last night") { WindDownSection(it) }
    @Test fun windDownSectionFirstTime() = paparazzi.bedShot("light", false, BedSamples.rest, "Last night") { WindDownSection(it) }
    @Test fun windDownBefore() = paparazzi.both(BedSamples.before, tab = 3, stack = wind)
    @Test fun windDownBreathing() = paparazzi.both(BedSamples.breathing, tab = 3, stack = wind)
    @Test fun windDownWords() = paparazzi.clearShot("dark", true, BedSamples.words, 3, wind)
    @Test fun windDownQuiet() = paparazzi.both(BedSamples.quiet, tab = 3, stack = wind)
    @Test fun windDownKept() = paparazzi.both(BedSamples.result, tab = 3, stack = wind)
    @Test fun windDownNoLevel() = paparazzi.both(BedSamples.noLevel, tab = 3, stack = wind)

    // P16 + P18 on Sleep debt
    @Test fun wakeMissionSteps() = paparazzi.bedBoth(BedSamples.steps, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeMissionTapOnly() = paparazzi.bedShot("light", false, BedSamples.tapOnly, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeMissionNoDetector() = paparazzi.bedShot("dark", true, BedSamples.noDetector, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeMissionNotAllowed() = paparazzi.bedShot("light", false, BedSamples.notAllowed, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeProofWatching() = paparazzi.bedBoth(BedSamples.watching, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeProofNoBeat() = paparazzi.bedShot("dark", true, BedSamples.noBeat, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeProofNoLevel() = paparazzi.bedShot("light", false, BedSamples.noLevelNote, "Sleep debt") { WakeMissionSection(it) }
    @Test fun wakeWindowRingingWithMission() = paparazzi.bedBoth(BedSamples.ringingWithMission, "Sleep debt") { WakeWindowSection(it) }

    // P16 / P18 on the alarm screen
    @Test fun alarmStepsPending() {
        val w = WakeUi(now - 20 * MIN, now + 10 * MIN, ringing = WakeWhy.LIGHT, lightAt = now, base = 54)
        paparazzi.alarmShot("dark", true, w, BedSamples.pending)
        paparazzi.alarmShot("light", false, w.copy(ringing = WakeWhy.END, lightAt = null), MissionUi(Mission.SQUATS, 3, now - MIN))
    }
    @Test fun alarmProofPlainStop() {
        val w = WakeUi(now, now, ringing = WakeWhy.PROOF)
        paparazzi.alarmShot("dark", true, w, MissionUi(Mission.STEPS, 6, now - 11 * MIN, plainStop = true))
        paparazzi.alarmShot("light", false, w, MissionUi(Mission.STEPS, 0, now, fallback = Missions.fallback(Mission.STEPS, false, true, true)))
    }

    // the log
    @Test fun bedsideLog() = paparazzi.both(BedSamples.log, tab = 3, stack = listOf("debt", X49.ROUTE + "bedside/log"))
    @Test fun bedsideLogEmpty() = paparazzi.clearShot("light", false, BedSamples.logEmpty, 3, listOf("debt", X49.ROUTE + "bedside/log"))
}
