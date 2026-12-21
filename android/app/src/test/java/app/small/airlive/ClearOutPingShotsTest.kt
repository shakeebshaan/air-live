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

/*
 * 4.3 fork PINGS renders: each section where IA.md puts it (drawn on its own detail frame so the goldens change only
 * when the section does), the alarm screen and the rounds bar. Made-up values only.
 */
private val now = Sample.now.toEpochMilli()
private const val MIN = 60_000L

internal fun Paparazzi.pingShot(name: String, dark: Boolean, st: UiState, title: String, body: @Composable (UiState) -> Unit) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
            Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
        }
    }
}

internal fun Paparazzi.pingBoth(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    pingShot("light", false, st, title, body)
    pingShot("dark", true, st, title, body)
}

internal object PingSamples {
    fun ui(prefs: Map<String, String> = emptyMap(), ping: PingUi = PingUi(sdk = 36)) = CS.ui.copy(out = OutUi(prefs = prefs, ping = ping))
    val plan = BedPlan(21 * 60 + 35, 7 * 60, 480, 60, 25, 12, 100)
    val rounds = IntervalRun(work = 160, rest = 120, round = 3, phase = IntervalPhase.WORK, phaseSecs = 42, secs = 402, bpm = 151, from = 122,
        works = listOf(95, 88), rests = listOf(70, 64))
}

class ClearOutPingShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun voiceCoachOn() = paparazzi.pingBoth(
        PingSamples.ui(mapOf(PingKeys.H9 to "1"), PingUi(sdk = 36, lastCall = "Kilometre 2, 5 minutes 30. Average heart 148.", lastCallAt = now - 40_000L)),
        "Record a route",
    ) { VoiceCoachSection(it) }

    @Test fun voiceCoachOff() = paparazzi.pingBoth(PingSamples.ui(), "Record a route") { VoiceCoachSection(it) }

    @Test fun voiceCoachNoVoice() = paparazzi.pingShot("light", false, PingSamples.ui(mapOf(PingKeys.H9 to "1", PingKeys.H9_PACE to "0"), PingUi(sdk = 34, voiceOk = false)), "Record a route") { VoiceCoachSection(it) }

    @Test fun sleepSoundsPick() = paparazzi.pingBoth(PingSamples.ui(mapOf(PingKeys.H16_KIND to "BROWN")), "Last night") { SleepSoundsSection(it) }

    @Test fun sleepSoundsPlaying() = paparazzi.pingBoth(
        PingSamples.ui(ping = PingUi(sdk = 36, sounds = SoundUi(SleepSound.RAIN, now - 12 * MIN, null, 56))), "Last night",
    ) { SleepSoundsSection(it) }

    @Test fun sleepSoundsFading() = paparazzi.pingShot("dark", true,
        PingSamples.ui(ping = PingUi(sdk = 36, sounds = SoundUi(SleepSound.DRONE, now - 28 * MIN, null, 56, fadeAt = now - 30_000L, settledAt = now - 12 * MIN, volume = 0.75f))), "Last night",
    ) { SleepSoundsSection(it) }

    @Test fun wakeWindowSet() = paparazzi.pingBoth(PingSamples.ui(mapOf(PingKeys.H15_END to "405", PingKeys.H15_LEN to "45"), PingUi(sdk = 36, exact = false)), "Sleep debt") { WakeWindowSection(it) }

    @Test fun wakeWindowArmed() = paparazzi.pingBoth(
        PingSamples.ui(ping = PingUi(sdk = 36, wake = WakeUi(now + 11 * 60 * MIN, now + 11 * 60 * MIN + 30 * MIN, base = 54))), "Sleep debt",
    ) { WakeWindowSection(it) }

    @Test fun lockRoundsRunning() = paparazzi.pingBoth(
        PingSamples.ui(ping = PingUi(sdk = 36)).copy(lab = LabUi(run = PingSamples.rounds, running = true)), "Heart tests",
    ) { LockRoundsSection(it) }

    @Test fun lockRoundsOlderPhone() = paparazzi.pingShot("light", false, PingSamples.ui(ping = PingUi(sdk = 34)), "Heart tests") { LockRoundsSection(it) }

    @Test fun alertsOn() = paparazzi.pingBoth(
        PingSamples.ui(mapOf(PingKeys.H10_AM to "1", PingKeys.H10_PM to "1", PingKeys.H13_CHARGE to "1", PingKeys.H13_BED to "1"), PingUi(sdk = 36, bed = PingSamples.plan, bedNights = 12)),
        "Alerts and reminders",
    ) { PingAlertSection(it) }

    @Test fun alertsNoPlan() = paparazzi.pingShot("light", false, PingSamples.ui(ping = PingUi(sdk = 36, bedNights = 1)), "Alerts and reminders") { PingAlertSection(it) }

    @Test fun outsideAndroid16() = paparazzi.pingBoth(PingSamples.ui(ping = PingUi(sdk = 36, promote = false)), "Outside the app") { PingOutSection(it) }

    @Test fun outsideOlderPhone() = paparazzi.pingShot("light", false, PingSamples.ui(ping = PingUi(sdk = 33)), "Outside the app") { PingOutSection(it) }

    @Test fun alarmScreen() {
        val w = WakeUi(now - 20 * MIN, now + 10 * MIN, ringing = WakeWhy.LIGHT, lightAt = now, base = 54)
        paparazzi.snapshot("dark") {
            AirTheme(true) { CompositionLocalProvider(LocalStill provides true, LocalDark provides true) { AlarmScreen(w, now, {}, {}, live = false) } }
        }
        paparazzi.snapshot("light") {
            AirTheme(false) { CompositionLocalProvider(LocalStill provides true, LocalDark provides false) { AlarmScreen(w.copy(ringing = WakeWhy.END, lightAt = null), now, {}, {}, live = false) } }
        }
    }
}

/** The large-text renders (tall frame). */
class ClearOutPingBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun wakeAndAlertsAtTwiceTheText() {
        paparazzi.pingShot("light", false, PingSamples.ui(ping = PingUi(sdk = 36, wake = WakeUi(now + 11 * 60 * MIN, now + 11 * 60 * MIN + 30 * MIN, base = 54))), "Sleep debt") { WakeWindowSection(it) }
        paparazzi.pingShot("dark", true, PingSamples.ui(mapOf(PingKeys.H10_AM to "1"), PingUi(sdk = 36, bed = PingSamples.plan, bedNights = 12)), "Alerts and reminders") { PingAlertSection(it) }
    }
}
