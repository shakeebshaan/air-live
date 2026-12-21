package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.Instant
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row B2 (Sleep) renders, CLEAR light, CLEAR dark and REDLINE: P2's alarm section with the stage worked out for older
 * mornings (through Eve.fillStages from the nights' stage runs); P4 / P13's wake-ups, fast-heart stretches and the 30-night
 * list with the bedroom check's light and loudness given back from the kept lines (Cycles.withKept), and the busiest slot's
 * bedroom line; P9's plan for a zone the old 60-city table did not have, and a polar one. Made-up nights.
 */
private object B2 {
    private const val MIN = 60_000L
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today = Sample.now.atZone(zone).toLocalDate()

    private fun bare(n: NightRead): NightRead = n.copy(
        bedroom = false,
        wakes = n.wakes.map { it.copy(lux = null, db = null) },
        fast = n.fast?.let { f -> f.copy(stretches = f.stretches.map { it.copy(lux = null, db = null) }) },
    )

    /** An older night as it was read while the check's samples were there: made-up light and loudness. */
    private fun checked(n: NightRead, k: Int): NightRead = n.copy(
        bedroom = true,
        wakes = n.wakes.mapIndexed { i, w -> w.copy(lux = (0.2 + (k * 7 + i * 3) % 11 * 0.3).toFloat(), db = (31 + (k * 5 + i * 7) % 17).toFloat()) },
        fast = n.fast?.let { f -> f.copy(stretches = f.stretches.map { it.copy(lux = (0.4 + k % 5 * 0.2).toFloat(), db = (36 + k % 9).toFloat()) }) },
    )

    private val all = CycSamples.full.nights

    /** The kept lines: the newest night's own, and those of every third older night. */
    private val kept: List<BedKept> = Cycles.keepOf(all.first()) +
        all.drop(1).mapIndexedNotNull { i, n -> if (i % 3 == 0) Cycles.keepOf(checked(n, i)) else null }.flatten()

    /** Every night read without the check's own samples (weeks on), the light and loudness given back from the kept lines. */
    val cycles: CyclesUi = CycSamples.full.copy(nights = all.map { Cycles.withKept(bare(it), kept) })
    val cyc: UiState = CycSamples.st(cycles)

    // P2: an alarm each morning over the made-up nights, the stages filled from their runs
    private val reads: List<AlarmRead> = all.take(13).mapIndexed { i, n ->
        val lastSleep = n.runs.filter { it.stage != 0 }.maxOf { it.toMs }
        val a = when (i % 3) {
            0 -> if (i % 2 == 0) lastSleep - 3 * MIN else n.endMs - 3 * MIN // the alarm ended it: in light sleep, or once awake
            1 -> n.endMs + 25 * MIN // woke before it
            else -> n.endMs - 30 * MIN // woke after it
        }
        AlarmRead(n.startMs - 60 * MIN, a)
    }
    private val recs: List<DayRec> = all.map { n ->
        val rem = n.runs.filter { it.stage == 1 }.sumOf { (it.toMs - it.fromMs) / MIN }.toInt()
        DayRec(n.date, night = Sleep(Instant.ofEpochMilli(n.startMs), Instant.ofEpochMilli(n.endMs), 420, rem = rem))
    }
    val alarm: UiState = EveSamples.ui(
        EveSamples.eve().copy(alarms = reads + AlarmRead(Sample.now.toEpochMilli() - 5 * MIN, EveSamples.alarm), stages = Eve.fillStages(emptyMap(), all, reads)),
        CS.ui.copy(ins = CS.ui.ins!!.copy(year = recs)),
    )

    /** P9: Yekaterinburg (not in the old table) and McMurdo in polar day. */
    val tripAny = HabitsSamples.habits(trip = Trip("Asia/Yekaterinburg", today.plusDays(9)))
    val tripPolar = HabitsSamples.habits(trip = Trip("Antarctica/McMurdo", today.plusDays(15)))
}

/** A section alone on a detail frame: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.alone3(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides true, LocalState provides st) {
                    Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

/** A whole screen: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.app3(st: UiState, tab: Int, stack: List<String>) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true) {
                    ClearApp(st, noop40, tab, stack, null, null)
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class SleepB2ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // P2: the stage for older mornings
    @Test fun alarmOlderMornings() = paparazzi.alone3(B2.alarm, "Last night") { AlarmWakeSection(it) }

    // P4 / P13: the bedroom check kept beside each night
    @Test fun wakeUpsKept() = paparazzi.alone3(B2.cyc, "Last night") { CyclesStageSections(it) }
    @Test fun fastHeartKept() = paparazzi.alone3(B2.cyc, "Last night") { CyclesHeartSections(it) }
    @Test fun nightsListKept() = paparazzi.app3(B2.cyc, 3, listOf("night", X49.ROUTE + "cycles/nights"))

    // P9: sunrise for any destination
    @Test fun tripAnyZone() = paparazzi.app3(B2.tripAny, 3, listOf("rhythm", X49.ROUTE + "habits/trip"))
    @Test fun tripPolar() = paparazzi.app3(B2.tripPolar, 3, listOf("rhythm", X49.ROUTE + "habits/trip"))
}
