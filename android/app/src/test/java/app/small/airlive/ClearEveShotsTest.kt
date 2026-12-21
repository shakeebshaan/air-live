package app.small.airlive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.5 fork E renders: the evening cards on Today, the band sheet's Tonight and syncing, Heart now's Share heart rate,
 * Last night's alarm and waking, Sleep debt's sleep opportunity, Settings > Alerts > Tonight and the Tonight screen,
 * each on its own frame (pingBoth, ClearOutPingShotsTest.kt) so the goldens change only when the piece does. Made-up
 * values only: the alarm times are laid around the sample's own made-up nights.
 */
private val now = Sample.now.toEpochMilli()
private const val MIN = 60_000L

internal object EveSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today = Sample.now.atZone(zone).toLocalDate()
    /** The next alarm: 05:15 tomorrow (made up), so the data check shows at the sample's 19:30. */
    val alarm: Long = today.plusDays(1).atTime(5, 15).atZone(zone).toInstant().toEpochMilli()

    fun eve(battery: Int? = 64, next: Long? = alarm, linkSince: Long? = now - 20 * MIN, pkts: Int = 0) = EveUi(
        ready = true, nextAlarm = next, alarmReadAt = now - 5 * MIN, battery = battery, batteryAt = now - 30 * MIN,
        linkSince = linkSince, pktsAtLink = pkts, alarms = listOf(AlarmRead(now - 5 * MIN, next ?: 0L)),
    )

    fun ui(e: EveUi = eve(), base: UiState = CS.ui, prefs: Map<String, String> = emptyMap()): UiState =
        base.copy(out = base.out.copy(eve = e, prefs = base.out.prefs + prefs))

    /** Linked 45 s with no heart rate packet: Share heart rate is off. */
    fun shareOff(battery: Int? = 14): UiState {
        val b = CS.ui.copy(bpm = null)
        return ui(eve(battery = battery, linkSince = now - 45_000L, pkts = b.hrPackets), b)
    }

    /** Ten made-up mornings around the sample's last ten nights: the alarm ended it, woke before it, woke after it, in turn. */
    fun mornings(): UiState {
        val nights = CS.ui.insight!!.year.filter { it.night != null && !it.date.isAfter(today) }.sortedBy { it.date }.takeLast(10)
        val reads = ArrayList<AlarmRead>()
        val stages = HashMap<java.time.LocalDate, String>()
        val up = HashMap<java.time.LocalDate, Int>()
        nights.forEachIndexed { i, d ->
            val n = d.night!!
            val end = n.end.toEpochMilli()
            val a = when (i % 3) { 0 -> end + 2 * MIN; 1 -> end + 25 * MIN; else -> end - 30 * MIN }
            reads += AlarmRead(n.start.toEpochMilli() - 60 * MIN, a)
            if (i % 3 == 0) stages[d.date] = if (i % 2 == 0) "light" else "REM"
            up[d.date] = 4 + (i * 7) % 20
        }
        return ui(eve().copy(alarms = reads + AlarmRead(now - 5 * MIN, alarm), stages = stages, outOfBed = up))
    }
}

@Composable
private fun Cards(content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) { content() }

class ClearEveShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun todayEvening() = paparazzi.pingBoth(EveSamples.shareOff(), "Today") { st ->
        Cards { ShareGuardCard(st); SleepOpportunityCard(st); DataCheckCard(st) }
    }

    @Test fun todayReady() = paparazzi.pingBoth(EveSamples.ui(), "Today") { st ->
        Cards { ShareGuardCard(st); SleepOpportunityCard(st); DataCheckCard(st) }
    }

    @Test fun todayNotReadyDrawsNothing() = paparazzi.pingShot("light", false, CS.ui, "Today") { st ->
        Cards { ShareGuardCard(st); SleepOpportunityCard(st); DataCheckCard(st); BandDataSection(st); AlarmWakeSection(st); SleepOpportunitySection(st) }
    }

    @Test fun bandSectionStale() {
        val h = CS.ui.history!!
        val old = java.time.Instant.ofEpochMilli(now - 190 * MIN)
        val st = EveSamples.ui(EveSamples.eve().copy(openNote = "Google Health is not on this phone, so Health Connect's settings opened instead."),
            CS.ui.copy(connected = false, bpm = null, history = h.copy(newest = old, stepsNewest = old, hrNewest = old)))
        paparazzi.pingBoth(st, "Fitbit Air") { BandDataSection(it) }
    }

    @Test fun bandSheet() = paparazzi.both(EveSamples.ui(), sheet = "band")

    @Test fun shareGuardNearby() {
        val st = EveSamples.ui(EveSamples.eve(linkSince = null), CS.ui.copy(connected = false, bpm = null, found = listOf(Found("Fitbit Air", "made-up", -62, heartRate = false))))
        paparazzi.pingBoth(st, "Heart now") { ShareGuardSection(it) }
    }

    @Test fun shareGuardStopped() {
        val b = CS.ui.copy(bpm = null, hrStaleS = 140)
        paparazzi.pingShot("dark", true, EveSamples.ui(EveSamples.eve(linkSince = now - 30 * MIN, pkts = b.hrPackets - 300), b), "Heart now") { ShareGuardSection(it) }
    }

    @Test fun alarmWake() = paparazzi.pingBoth(EveSamples.mornings(), "Last night") { AlarmWakeSection(it) }

    @Test fun alarmWakeFirstDay() = paparazzi.pingShot("light", false, EveSamples.ui(), "Last night") { AlarmWakeSection(it) }

    @Test fun sleepOpportunity() = paparazzi.pingBoth(EveSamples.ui(), "Sleep debt") { SleepOpportunitySection(it) }

    @Test fun sleepOpportunityNoAlarm() = paparazzi.pingShot("light", false, EveSamples.ui(EveSamples.eve(next = null)), "Sleep debt") { SleepOpportunitySection(it) }

    @Test fun sleepOpportunityNone() = paparazzi.pingShot("dark", true, EveSamples.ui(EveSamples.eve(next = null), CS.ui.copy(ins = null)), "Sleep debt") { SleepOpportunitySection(it) }

    @Test fun alertsTonight() = paparazzi.pingBoth(EveSamples.ui(prefs = mapOf(EveKeys.P1_NOTE to "1")), "Alerts and reminders") { EveAlertsSection(it) }

    @Test fun tonightScreen() = paparazzi.both(EveSamples.ui(EveSamples.eve(battery = 14)), stack = listOf(Daily.ROUTE + "tonight"))
}

/** The Tonight screen at 200 % text. */
class ClearEveBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun tonightBigText() = paparazzi.clearShot("light", false, EveSamples.shareOff(), stack = listOf(Daily.ROUTE + "tonight"))
}
