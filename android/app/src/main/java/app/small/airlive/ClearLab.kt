package app.small.airlive

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.FrontHand
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.ScatterPlot
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Upgrade
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.material.icons.rounded.FlipToBack
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId

/*
 * Air Live 4.1: the Heart tests screen (IA.md `tests`), its card on the Heart tab, and the frame every test screen
 * shares (what it does and needs, Start / Stop, the live part, the result, the history of its number). The tests' own
 * parts live in their files; this file only routes "test:<id>" to them.
 */

val LAB_IDS = setOf("tests")

fun labIcon(id: String): ImageVector = when (id) {
    "breathe" -> Icons.Rounded.Air
    "standup" -> Icons.Rounded.Upgrade
    "calm" -> Icons.Rounded.SelfImprovement
    "intervals" -> Icons.Rounded.Timer
    "session" -> Icons.Rounded.Sell
    "walk" -> Icons.Rounded.DirectionsWalk
    "pattern" -> Icons.Rounded.ScatterPlot
    "warmup" -> Icons.Rounded.LocalFireDepartment
    "realmax" -> Icons.Rounded.Speed
    "steady" -> Icons.Rounded.FrontHand
    "balance" -> Icons.Rounded.Accessibility
    "jump" -> Icons.Rounded.Insights
    "asleep" -> Icons.Rounded.Hotel
    "winddown" -> Icons.Rounded.Bedtime
    "smooth" -> Icons.Rounded.Waves
    "gait" -> Icons.Rounded.DirectionsWalk
    // 4.4
    "steptest" -> Icons.Rounded.Stairs
    "flip" -> Icons.Rounded.FlipToBack
    "zonekeep" -> Icons.Rounded.CenterFocusStrong
    "pursuer" -> Icons.AutoMirrored.Rounded.DirectionsRun
    "reaction" -> Icons.Rounded.TouchApp
    "surfer" -> Icons.Rounded.Timeline
    else -> x411Icon(id) ?: x412Icon(id) ?: x414bIcon(id) ?: Icons.Rounded.MonitorHeart
}

/** A kept number as text with its unit ("38 cm", "12 bpm"). */
fun labValue(r: LabResult): String {
    // P-13 (critic round 1): the pursuer's time held off reads m:ss, as on its live and result screens
    if (r.key == GameKeys.PURSUER) return TrackMath.clock(kotlin.math.round(r.value).toLong())
    val def = LabMetrics.byKey[r.key] ?: return Fmt.count(r.value.toInt())
    if (def.unit.isEmpty()) return "${def.fmt(r.value)} of 100" // the unitless kept numbers are all scores from 0 to 100
    return def.fmt(r.value) + if (def.unit.isEmpty()) "" else (if (def.unit == "%") " %" else " ${def.unit}")
}

/** "today", "yesterday", "Sun 6 Dec" for a result. */
@Composable
fun labWhen(t: Long): String {
    val zone = ZoneId.systemDefault()
    val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    return Fmt.date(d, java.time.LocalDate.now(LocalClock.current))
}

/** The Heart tab's card #9 (IA.md: appears with build 4.1). */
@Composable
fun HeartTestsCard(s: UiState) {
    val nav = LocalNav.current
    val last = s.lab.results.lastOrNull { r -> LabKinds.tests.any { it.key == r.key } }
    SummaryCard(
        Icons.Rounded.MonitorHeart, "Heart tests",
        last?.let { labValue(it) },
        line = last?.let { r -> (LabKinds.tests.firstOrNull { it.key == r.key }?.name ?: "") + " · " + labWhen(r.t) }
            ?: "breathing, stand-up, walk test and ${LabKinds.tests.size - 3} more",
        status = if (s.lab.running) Tone.NEUTRAL to "Running" else null,
    ) { nav.open("tests") }
}

/** IA.md `tests`: every test, its last result, each opens its own run screen. */
@Composable
fun TestsScreen(s: UiState) {
    val nav = LocalNav.current
    val info = InfoText(
        what = "Short tests you start yourself. Each reads your band's live heart rate or the phone's own sensors.",
        how = "Each test says how it works out its number on its own screen; every result is kept on this phone with its history.",
        from = "Heart rate: your band. Motion, pressure and GPS: this phone. Results: worked out on this phone.",
        good = "These are home tests, not medical ones: compare yourself with yourself.",
    )
    DetailScreen("Heart tests", info) {
        Section("Tests") {
            RowGroup {
                // round 6 C-147: the recovery test has its row here too (Tools promises it), not only HEART's ask once a value exists
                ListRow("Recovery test", "Recovery after effort", Icons.Rounded.Timer, chevron = true) { nav.open("recovery") }
                LabKinds.tests.forEach { k ->
                    Divider()
                    val last = k.key?.let { s.lab.last(it) }
                    ListRow(
                        k.name,
                        // round 6 C-148: Time to calm's value here is the last spike (its page leads with today's average): named so
                        last?.let { (if (k.id == "calm") "Last spike, " else "") + "${labWhen(it.t)} · ${k.takes}" } ?: k.takes,
                        labIcon(k.id),
                        value = last?.let { labValue(it) },
                        pill = if (s.lab.running && s.lab.run?.kind == k.id) Tone.NEUTRAL to "Running" else null,
                        chevron = true,
                    ) { nav.open("test:${k.id}") }
                }
            }
        }
        // 4.11 Heart checks: morning check, downshift, breathing pace, slow breath out, chest breathing, threshold,
        // stand-ups through the day, check-up day, add a session afterwards (each opens its own screen)
        Section("Checks") {
            RowGroup {
                LabKinds.checks.forEachIndexed { i, k ->
                    if (i > 0) Divider()
                    val last = k.key?.let { s.lab.last(it) }
                    ListRow(
                        k.name,
                        last?.let { "${labWhen(it.t)} · ${k.takes}" } ?: k.takes,
                        labIcon(k.id),
                        value = last?.let { labValue(it) },
                        pill = if (s.lab.running && s.lab.run?.kind == k.id) Tone.NEUTRAL to "Running" else null,
                        chevron = true,
                    ) { nav.open("test:${k.id}") }
                }
            }
        }
        // 4.12 Strength and movement: strength benchmarks, range-of-motion angles, stair power, walk-to-run sessions
        if (LabKinds.strength.isNotEmpty()) Section("Strength and movement") {
            RowGroup {
                LabKinds.strength.forEachIndexed { i, k ->
                    if (i > 0) Divider()
                    val last = k.key?.let { s.lab.last(it) }
                    ListRow(
                        k.name,
                        last?.let { "${labWhen(it.t)} · ${k.takes}" } ?: k.takes,
                        labIcon(k.id),
                        value = last?.let { labValue(it) },
                        pill = if (s.lab.running && s.lab.run?.kind == k.id) Tone.NEUTRAL to "Running" else null,
                        chevron = true,
                    ) { nav.open("test:${k.id}") }
                }
            }
        }
        // 4.4 K1, K2, K4, K6: the games, each with its personal best
        Section("Games") {
            RowGroup {
                LabKinds.games.forEachIndexed { i, k ->
                    if (i > 0) Divider()
                    val best = k.key?.let { gameBest(it, s) }
                    ListRow(
                        k.name,
                        best?.let { "Personal best · ${labWhen(it.t)}" } ?: k.takes,
                        labIcon(k.id),
                        value = best?.let { labValue(it) },
                        pill = if (s.lab.running && s.lab.run?.kind == k.id) Tone.NEUTRAL to "Running" else null,
                        chevron = true,
                    ) { nav.open("test:${k.id}") }
                }
            }
        }
        // 4.3 H21: the interval trainer's rounds on the lock screen
        LockRoundsSection(s)
    }
}

/** "test:<id>": each test's own screen. */
@Composable
fun LabScreen(id: String, s: UiState) = when (id) {
    "breathe" -> BreathScreen(s)
    "standup" -> StandScreen(s)
    "calm" -> CalmScreen(s)
    "intervals" -> IntervalScreen(s)
    "pattern" -> PatternScreen(s)
    "warmup" -> WarmScreen(s)
    "realmax" -> RealMaxScreen(s)
    "session" -> SessionScreen(s)
    "walk" -> WalkScreen(s)
    "asleep" -> AsleepScreen(s)
    "winddown" -> WindDownScreen(s)
    "steady" -> SteadyScreen(s)
    "balance" -> BalanceScreen(s)
    "jump" -> JumpScreen(s)
    "sensorlab" -> SensorLabScreen(s)
    "gait" -> GaitScreen(s)
    "smooth" -> SmoothScreen(s)
    in GAME_IDS -> GameScreen(id, s)
    in SENSE_TEST_IDS -> SenseTestScreen(id, s)
    // 4.11
    in ChecksTests.IDS -> ChecksTestScreen(id, s)
    in EffortTests.IDS -> EffortTestScreen(id, s)
    in StrapTests.IDS -> StrapTestScreen(id, s)
    // 4.12
    in StrengthTests.IDS -> StrengthTestScreen(id, s)
    in MeasureTests.IDS -> MeasureTestScreen(id, s)
    // 4.14b
    in ArcadeTests.IDS -> ArcadeTestScreen(id, s)
    else -> DetailScreen("Not found", null) { EmptyBlock("This test is not in this build.") }
}

/**
 * The frame of a test screen. Before: what it does, what it takes, the test's options ([intro]) and Start (or why it
 * cannot start: [blocked]; a band test without a live band shows Connect). Running: [live] and Stop. Finished:
 * [result] and Done. Below: the results kept so far and the history of [LabKind.key].
 */
@Composable
fun LabFrame(
    id: String,
    s: UiState,
    info: InfoText,
    blocked: String? = null,
    startArg: () -> String = { "" },
    startLabel: String = "Start",
    intro: @Composable ColumnScope.() -> Unit = {},
    live: @Composable ColumnScope.(LabRun) -> Unit,
    result: @Composable ColumnScope.(LabRun) -> Unit = live,
    below: @Composable ColumnScope.() -> Unit = {},
) {
    val a = LocalActs.current
    val kind = LabKinds.of(id)
    val run = s.lab.run?.takeIf { it.kind == id }
    val running = run != null && s.lab.running
    // a finished test's result goes when the screen is left
    DisposableEffect(id) { onDispose { if (!Lab.running) a.lab(LabCmd.Close) } }
    DetailScreen(kind?.name ?: id, info) {
        when {
            running -> Section("Now") {
                if (!s.lab.voiceOk) { ToneLine("This phone has no voice for its language: add one in Android's Settings > Text-to-speech output.", Tone.WATCH); Spacer(Modifier.height(8.dp)) }
                live(run!!)
                Spacer(Modifier.height(16.dp))
                OutlinedButton("Stop") { a.lab(LabCmd.Stop) }
            }
            run != null -> Section("Result") {
                result(run)
                Spacer(Modifier.height(16.dp))
                TonalButton("Done") { a.lab(LabCmd.Close) }
            }
            else -> Section("How it works") {
                T(kind?.what ?: "", AirType.body)
                Note(kind?.takes ?: "")
                intro()
                Spacer(Modifier.height(16.dp))
                val bandOff = id in LabTests.BAND && !(s.connected && s.bpm != null)
                // round 6 C-147: the simulated heart rate feeds no test: said here, before Start
                val simRefused = LabGate.refusal(id, s.out.guard.sim, false, true, true)
                when {
                    s.past -> Note("Tests run on today only.")
                    simRefused != null -> EmptyBlock(simRefused)
                    blocked != null -> EmptyBlock(blocked)
                    bandOff -> EmptyBlock("Connect your band first: this test reads its live heart rate.", CardAction("Connect") { a.scan() })
                    s.lab.running -> { val nv = LocalNav.current; EmptyBlock("Another test is running: stop it first.", s.lab.run?.kind?.let { k -> CardAction("Open") { nv.open("test:$k") } }) } // round 6 C-148: a link to it
                    else -> FilledButton(startLabel) { a.lab(LabCmd.Start(id, startArg())) }
                }
                s.lab.refusal(id)?.let { Spacer(Modifier.height(8.dp)); ToneLine(it, Tone.WATCH) }
            }
        }
        below()
        kind?.key?.let { LabHistory(it, s) }
    }
}

/** The results of one number, newest first, and its history view. */
@Composable
fun LabHistory(key: String, s: UiState, title: String = "Your results") {
    val nav = LocalNav.current
    val all = s.lab.of(key)
    Section(title) {
        if (all.isEmpty()) {
            EmptyBlock("Your results show here after your first try.")
            return@Section
        }
        RowGroup {
            all.takeLast(5).reversed().forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(labWhen(r.t), r.extra.takeIf { it.isNotBlank() }?.replace(';', ','), value = labValue(r))
            }
        }
        Spacer(Modifier.height(8.dp))
        TextButton("History of ${LabMetrics.byKey[key]?.name?.let { n -> if (n.length > 1 && n[1].isUpperCase()) n else n.replaceFirstChar { it.lowercase() } } ?: "this number"}") { nav.open("number:$key") }
    }
}

/** The worked-out source line every test result carries. */
@Composable
fun LabWorkedOut(info: InfoText) = WorkedOut(info)
