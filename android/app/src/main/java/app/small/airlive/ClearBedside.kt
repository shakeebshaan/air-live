package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

// 4.9 fork B on screen: P15 wind-down exercises (Last night section, the "test:winddown" screen), P16 wake missions and
// P18 wake proof from the wrist (Sleep debt, under the wake window; the alarm screen's mission block), and
// "x49:bedside/log" (every mission and every ring again).

private const val R_LOG = X49.ROUTE + "bedside/log"

private val WIND_INFO = InfoText(
    what = "Three guided ways to switch off in bed, each ending by itself when your heart settles to your resting heart rate.",
    how = "A word shuffle shows an easy word to picture every 10 seconds (no word again within ${WindDown.NO_REPEAT}); a body scan " +
        "names one part of the body every 20 seconds, from the toes up; 4-7-8 breathing paces in 4 s, hold 7, out 8 (the voice " +
        "calls the first ${WindDown.SPOKEN_BREATHS} breaths). The cues stop at the first minute your heart's 5-minute average " +
        "reaches your band's resting heart rate; the time kept is the fall-asleep timer's settle (held ${AsleepTest.HOLD} minutes " +
        "within ${AsleepTest.SLACK} bpm). A way's usual is the middle of its runs, from ${WindDown.MIN_RUNS}.",
    from = "Your band's live heart rate; the cues and the timing worked out on this phone; the voice is the phone's own.",
    good = "Compare way with way: the one with the shortest usual settles you fastest. A heart number, not a measure of sleep.",
)

private val MISSION_INFO = InfoText(
    what = "Wake missions make the alarm ask for proof that you are up before it stops: 20 steps or 10 squats.",
    how = "While the smart wake window's alarm rings, Stop on the alarm screen and on its notification is replaced by the count. " +
        "Steps come from this phone's step detector, squats from the rep counter on its motion sensor; at the goal the alarm stops " +
        "by itself. Snooze stays, and the mission starts again with the next ring. After ${MissionRun.PLAIN_STOP_MS / 60_000} " +
        "minutes of ringing a plain Stop comes back; a phone without the sensor (or without the step permission) needs a tap.",
    from = "This phone's own sensors, only while the alarm rings.",
)

private val PROOF_INFO = InfoText(
    what = "After you stop the alarm, it rings again while your heart stays near its overnight middle and the phone lies still.",
    how = "For ${ProofWatch.WINDOW_MS / 60_000} minutes after Stop: your band's live heart rate, as a 30-second average, no more " +
        "than ${ProofWatch.SLACK} bpm above the night's middle value, and no movement from the phone, both for " +
        "${ProofWatch.STILL_MS / 60_000} minutes in a row = it rings again. The middle value is the middle of your band's live " +
        "heart rate since the window was armed (with under 10 minutes of it, your band's resting heart rate). A gap in the beats " +
        "starts the 5 minutes again, and with no live heart rate it never rings. At most ${ProofWatch.MAX_RINGS} times a morning.",
    from = "Your band's live heart rate (the link stays on overnight) and this phone's motion sensor.",
    good = "Lying still with a calm heart after the alarm usually means you went back to sleep.",
)

private val LOG_INFO = InfoText(
    what = "Every wake mission and every time the alarm rang again, newest first, for the last 120 days.",
    how = "A mission's time runs from the ring to the stop: done (the count reached), a plain Stop after 10 minutes, or a tap " +
        "when the phone could not count. A ring again shows the middle value it used and how long after the stop it came.",
    from = "This phone's own log.",
)

private fun windRunInfo(r: WindDownRun?) = InfoText(
    what = "How long a wind-down exercise takes until your heart settles to your resting heart rate.",
    how = "The level it waits for is your band's resting heart rate${r?.level?.let { " ($it bpm)" } ?: ""}. Each minute's average of the " +
        "band's readings (20 or more) makes a 5-minute rolling average; the cues stop at the first minute it is at or below the " +
        "level, and the time kept is when it then stays within ${AsleepTest.SLACK} bpm above it for ${AsleepTest.HOLD} more minutes." +
        (r?.settled?.takeIf { r.confirmed }?.let { " This time: settled at minute $it." } ?: "") +
        " It is a heart number, not a measure of sleep itself.",
    from = "Heart rate: your band, live. The timing: worked out on this phone.",
    good = "Compare night with night and way with way: a quicker settle often follows a calm evening.",
)

/** "2 more runs" until a way's usual shows. */
private fun moreRuns(n: Int): String = (WindDown.MIN_RUNS - n).coerceAtLeast(1).let { "$it more run${if (it == 1) "" else "s"}" }

private fun wayIcon(w: WindWay): ImageVector = when (w) {
    WindWay.WORDS -> Icons.Rounded.TextFields
    WindWay.SCAN -> Icons.Rounded.Accessibility
    WindWay.BREATH -> Icons.Rounded.Air
}

@Composable
private fun ColumnScope.gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun clockOf(t: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime())

// ---------------------------------------------------------------- P15 on Last night

/** Last night, after the fall-asleep timer (today only). */
@Composable
fun WindDownSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val stats = remember(s.lab.results) { WindDown.byWay(s.lab.results) }
    val level = AsleepTest.bandRest(s)
    Section("Wind-down exercises", WIND_INFO) {
        T("Three ways to switch off in bed. Each ends by itself when your heart reaches your resting heart rate, and the time it took is kept.", AirType.body)
        gap()
        RowGroup {
            WindWay.entries.forEachIndexed { i, w ->
                if (i > 0) Divider()
                val st = stats.first { it.way == w }
                ListRow(w.label, w.what, wayIcon(w), value = st.median?.let { Fmt.dur(it.roundToInt()) }, chevron = true) {
                    a.lab(LabCmd.Pref(BedsideKeys.WAY, w.id))
                    nav.open("test:winddown")
                }
            }
        }
        gap(8)
        T(
            WindDown.fastestLine(stats)
                ?: if (stats.all { it.n == 0 }) "Each way shows its usual time after ${WindDown.MIN_RUNS} runs of it."
                else "A way's usual time shows after ${WindDown.MIN_RUNS} runs of it (${stats.joinToString(", ") { "${it.way.label.replaceFirstChar { c -> c.lowercase() }} ${it.n}" }} so far).",
            AirType.body,
        )
        gap(8)
        Note(
            if (level == null) "It waits for your band's resting heart rate: none yet."
            else "It waits for your resting heart rate: $level bpm, from your band. The band link stays on until your heart settles, which costs band battery.",
        )
    }
}

// ---------------------------------------------------------------- P15 the test screen ("test:winddown")

@Composable
fun WindDownScreen(s: UiState) {
    val a = LocalActs.current
    val level = AsleepTest.bandRest(s)
    val way = WindWay.of(s.lab.prefs[BedsideKeys.WAY])
    val voice = s.lab.prefs[BedsideKeys.VOICE] == "1"
    val shown = s.lab.run as? WindDownRun
    val stats = remember(s.lab.results) { WindDown.byWay(s.lab.results) }
    LabFrame(
        "winddown", s, windRunInfo(shown),
        blocked = if (level == null) "Your band has no resting heart rate yet: it is the level the exercise waits for." else null,
        startArg = { WindDown.arg(way, voice) },
        intro = {
            gap()
            T("Way", AirType.label, color = air.text2)
            gap(8)
            ChoiceChips(WindWay.entries.map { it.label }, way.ordinal) { a.lab(LabCmd.Pref(BedsideKeys.WAY, WindWay.entries[it].id)) }
            gap(8)
            Note(way.what + ".")
            gap(8)
            RowGroup {
                SwitchRow("Read it out", "The phone's own voice; off = words on a dim screen", voice) { a.lab(LabCmd.Pref(BedsideKeys.VOICE, if (it) "1" else null)) }
            }
            level?.let { gap(8); ValueRows(listOf(Triple("Your resting heart rate", "what the exercise waits for", "$it bpm"))) }
            gap(8)
            Note("Lie down, press Start and leave the phone on the bed. It ends by itself when your heart settles (at most ${WindDown.MAX_MIN} minutes). The band link stays on until then, which costs band battery. With Read it out on, turn the screen off: the exercise goes on. With it off, the screen stays on, for the words.")
        },
        live = { r -> WindBody(r as? WindDownRun ?: WindDownRun(), live = true, stats) },
        result = { r -> WindBody(r as? WindDownRun ?: WindDownRun(), live = false, stats) },
        below = { WayStats(stats) },
    )
}

/** The cue now: large words on a quiet panel, the breathing pacer's phase bar. */
@Composable
fun WindCuePanel(r: WindDownRun) {
    Panel(Modifier.fillMaxWidth()) {
        val q = r.quietAt
        val c = r.cue
        when {
            q != null -> {
                T("Quiet now", AirType.headline, Modifier.fillMaxWidth(), align = TextAlign.Center)
                gap(8)
                T("Your heart reached your resting heart rate at minute $q, so the cues stopped.", AirType.body, Modifier.fillMaxWidth(), color = air.text2, align = TextAlign.Center)
            }
            c != null -> {
                T(c.text.replaceFirstChar { it.uppercase() }, AirType.headline, Modifier.fillMaxWidth(), align = TextAlign.Center)
                c.sub?.let { gap(8); T(it, AirType.body, Modifier.fillMaxWidth(), color = air.text2, align = TextAlign.Center) }
                if (c.phase != null) {
                    gap()
                    val into = (r.elapsedS * 1000L - c.fromMs).coerceIn(0L, c.lenMs)
                    ProgressBar(into.toFloat() / c.lenMs)
                }
            }
            else -> T("Waiting for the band…", AirType.body, Modifier.fillMaxWidth(), align = TextAlign.Center)
        }
    }
}

/** Keeps the screen on while this is shown (the view's own flag; the window's follows ScreenUse). */
@Composable
private fun KeepScreenOn() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun ColumnScope.WindBody(r: WindDownRun, live: Boolean, stats: List<WayStat>) {
    val level = r.level
    if (live) {
        // C-37 (critic round 2): the window no longer keeps the screen on here (the phone lies on the bed); with Read it
        // out off the cue words are read off the screen, so it stays on while they show
        if (!r.voice) KeepScreenOn()
        WindCuePanel(r)
        gap()
        ValueUnit(TrackMath.clock(r.elapsedS.toLong()), "in bed · ${r.way.label}", AirType.numL)
        gap(4)
        T(listOfNotNull(r.bpm?.let { "$it bpm now" }, r.roll?.let { "5-minute average $it" }).joinToString(" · ").ifEmpty { "Waiting for the band…" }, AirType.bodyStrong)
        gap(4)
        val st = r.settled
        ToneLine(
            when {
                level == null -> "No resting heart rate from your band yet."
                st != null -> "Reached $level bpm at minute $st; holding (${(r.mins.size - st).coerceIn(0, AsleepTest.HOLD)} of ${AsleepTest.HOLD} min)"
                else -> "Waiting for the 5-minute average to reach $level bpm"
            },
            null,
        )
    } else {
        if (!r.confirmed || r.settled == null) {
            ToneLine(r.why ?: "Nothing kept.", Tone.WATCH)
        } else {
            ValueUnit("${r.settled}", "min to settle", AirType.numL)
            gap(4)
            val st = stats.first { it.way == r.way }
            T(
                st.median?.let { "Your usual with ${r.way.label.replaceFirstChar { c -> c.lowercase() }}: ${Fmt.dur(it.roundToInt())} over ${st.n} runs." }
                    ?: "${r.way.label}: ${st.n} of ${WindDown.MIN_RUNS} runs for a usual.",
                AirType.body,
            )
        }
    }
    if (r.mins.size >= 2 && level != null) {
        gap()
        var sel by remember(r.mins.size) { mutableStateOf<Int?>(null) }
        val n = r.mins.size
        val step = maxOf(1, (n + 4) / 5)
        AirChart(
            ChartData(
                ChartKind.LINE, r.mins.map { it?.toDouble() }, (0 until n).map { "minute ${it + 1}" },
                (0 until n step step).map { it to "${it + 1} min" }, "bpm", { Fmt.bpm(it) },
                "Your heart each minute of the wind-down against your resting heart rate of $level beats per minute" + (r.settled?.let { "; it reached it at minute $it." } ?: "."),
                goal = level.toDouble(), goalLabel = "$level", marks = listOfNotNull(r.settled?.let { (it - 1).coerceIn(0, n - 1) to "Settled" }),
            ),
            sel, { sel = it }, plot = 160.dp,
        )
    }
    gap(8)
    LabWorkedOut(windRunInfo(r))
}

@Composable
private fun WayStats(stats: List<WayStat>) {
    Section("Your ways") {
        ValueRows(stats.map { st ->
            Triple(st.way.label, if (st.n == 0) "no runs yet" else "${st.n} run${if (st.n == 1) "" else "s"}", st.median?.let { Fmt.dur(it.roundToInt()) } ?: moreRuns(st.n))
        })
        WindDown.fastestLine(stats)?.let { gap(8); T(it, AirType.body) }
        gap(8)
        Note("A way's usual is the middle value of its kept runs. Worked out on this phone.")
    }
}

// ---------------------------------------------------------------- P16 on the alarm screen

/** The alarm screen's block while a mission holds Stop back: the count, its bar and when a plain Stop comes back. */
@Composable
fun MissionBlock(m: MissionUi) {
    val zone = LocalClock.current.zone
    Column(Modifier.fillMaxWidth()) {
        T(Missions.progress(m), AirType.titleL, Modifier.fillMaxWidth(), align = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        ProgressBar(if (m.mission.goal == 0) 1f else m.count.toFloat() / m.mission.goal)
        Spacer(Modifier.height(12.dp))
        T(Missions.task(m), AirType.body, Modifier.fillMaxWidth(), align = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        T("A plain Stop comes back at ${clockOf(m.plainAt, zone)}, after ${MissionRun.PLAIN_STOP_MS / 60_000} minutes of ringing.", AirType.secondary, Modifier.fillMaxWidth(), air.text2, align = TextAlign.Center)
    }
}

private fun howWords(how: String): String = when (how) {
    "done" -> "done"
    "plain" -> "plain Stop after 10 min"
    else -> "a tap"
}

// ---------------------------------------------------------------- P16, P18 on Sleep debt

/** Sleep debt, right after the smart wake window (today only). */
@Composable
fun WakeMissionSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val zone = clock.zone
    val now = clock.millis()
    val m = Mission.of(s.out.pref(BedsideKeys.MISSION))
    val b = s.out.bedside
    Section("Wake missions", MISSION_INFO) {
        T("Stop needs", AirType.label, color = air.text2)
        gap(8)
        ChoiceChips(Mission.entries.map { it.label }, m.ordinal) { i ->
            a.out(OutCmd.Pref(BedsideKeys.MISSION, Mission.entries[i].takeIf { it != Mission.TAP }?.id))
        }
        gap(8)
        Note(
            when (m) {
                Mission.TAP -> "Stop and Snooze work as they always have."
                Mission.STEPS -> "While the alarm rings, its Stop becomes a step count: walk 20 steps and it stops by itself. Counted by this phone's step detector."
                Mission.SQUATS -> "While the alarm rings, its Stop becomes a squat count: do 10 squats with the phone in your hand or a pocket and it stops by itself. Counted by the rep counter on the phone's motion sensor."
            },
        )
        val fb = Missions.fallback(m, s.hasStepSensor, s.stepsAllowed, true)
        if (fb != null) {
            gap(8)
            ToneLine(fb, Tone.WATCH)
            if (m == Mission.STEPS && s.hasStepSensor && !s.stepsAllowed) TextButton("Allow step counting") { a.allowMotion() }
        }
        if (m != Mission.TAP) {
            gap(8)
            Note("Snooze still works, and the mission starts again with the next ring. After ${MissionRun.PLAIN_STOP_MS / 60_000} minutes of ringing a plain Stop comes back, so the alarm never locks you in.")
        }
        if (m != Mission.TAP && s.out.ping.wake == null && b.proof == null) { gap(8); Note("It works on the smart wake window's alarm above: arm the window for tonight.") }
        b.mission?.takeIf { !it.canStop }?.let { mu ->
            gap()
            Panel(Modifier.fillMaxWidth()) {
                T("Ringing now: ${Missions.progress(mu)}", AirType.bodyStrong)
                gap(8)
                ProgressBar(mu.count.toFloat() / mu.mission.goal.coerceAtLeast(1))
            }
        }
        val recent = b.missions.takeLast(5).reversed()
        if (recent.isNotEmpty()) {
            gap()
            T("Recent mornings", AirType.label, color = air.text2)
            gap(8)
            ValueRows(recent.map { l ->
                Triple(Fmt.date(BedsideLogs.day(l.t, zone), BedsideLogs.day(now, zone)), "${l.mission.label} · ${howWords(l.how)}", BedsideLogs.secs(l.secs))
            })
            TextButton("Every mission and ring again") { nav.open(R_LOG) }
        }
    }
    Section("Wake proof from the wrist", PROOF_INFO) {
        RowGroup {
            SwitchRow("Wake proof", "Rings again if your heart stays near its overnight middle and the phone lies still for 5 minutes after Stop", s.out.on(BedsideKeys.PROOF)) {
                a.out(OutCmd.Switch(BedsideKeys.PROOF, it))
            }
        }
        b.proof?.let { p ->
            gap()
            Panel(Modifier.fillMaxWidth()) {
                T("Watching until ${clockOf(p.until, zone)}", AirType.titleS)
                gap(8)
                val from = if (p.middleFrom == "live") "the middle of your live heart rate overnight" else "your band's resting heart rate"
                val stillMin = (ProofWatch.STILL_MS / 60_000).toInt()
                when (p.state) {
                    ProofState.NO_BEAT -> ToneLine("No live heart rate from the band: the check is off until it comes back.", Tone.WATCH)
                    else -> {
                        val still = ((now - p.stillSince) / 60_000).toInt().coerceIn(0, stillMin)
                        T(listOfNotNull(p.avg?.let { "Heart $it bpm" }, "overnight middle ${p.middle} bpm").joinToString(" · "), AirType.bodyStrong)
                        gap(4)
                        T("$still of $stillMin still minutes: heart no more than ${ProofWatch.SLACK} bpm above its overnight middle, phone not moving.", AirType.body)
                    }
                }
                gap(4)
                Note("The overnight middle: $from." + when (p.rings) { 0 -> ""; 1 -> " Rang again once this morning."; else -> " Rang again ${p.rings} times this morning." })
                gap()
                TonalButton("I am up: stop watching", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Bedside(BedsideCmd.EndProof)) }
            }
        }
        b.proofNote?.let { gap(8); ToneLine(it, Tone.WATCH) }
        gap(8)
        Note("It needs the band linked overnight with the wake window armed; with no live heart rate it never rings. At most ${ProofWatch.MAX_RINGS} times a morning, for ${ProofWatch.WINDOW_MS / 60_000} minutes after each Stop.")
        if (b.proofs.isNotEmpty()) {
            gap(8)
            val wk = BedsideLogs.proofsWeek(b.proofs, now)
            T("Rang again $wk time${if (wk == 1) "" else "s"} in the last 7 days.", AirType.body)
        }
    }
}

// ---------------------------------------------------------------- "x49:bedside..." screens

/** A fork B screen by its id ("x49:bedside..."). */
@Composable
fun BedsideScreen(id: String, s: UiState) {
    when (id) {
        "bedside/log" -> BedsideLogScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
private fun BedsideLogScreen(s: UiState) {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = BedsideLogs.day(clock.millis(), zone)
    val b = s.out.bedside
    DetailScreen("Wake missions and proofs", LOG_INFO) {
        Section("Wake missions") {
            if (b.missions.isEmpty()) EmptyBlock("No wake mission yet: choose one under Sleep debt > Wake missions.")
            else ValueRows(b.missions.reversed().map { l ->
                Triple("${Fmt.date(BedsideLogs.day(l.t, zone), today)} ${clockOf(l.t, zone)}", "${l.mission.label} · ${howWords(l.how)}", BedsideLogs.secs(l.secs))
            })
        }
        Section("Rang again (wake proof)") {
            if (b.proofs.isEmpty()) EmptyBlock("The wake proof has not rung again yet.")
            else ValueRows(b.proofs.reversed().map { l ->
                Triple("${Fmt.date(BedsideLogs.day(l.t, zone), today)} ${clockOf(l.t, zone)}", "overnight middle ${l.middle} bpm", "${BedsideLogs.secs(l.secs)} after Stop")
            })
            gap(8)
            Note("Kept on this phone for ${BedsideLogs.KEEP_DAYS} days.")
        }
    }
}
