package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.6 fork R renders: Y2 the checkpoint dot on a recording (healthy, late, stopped, picked up, closed), and on the Record a
 * route screen under the Stop button (Heart now and Band and data are taller than the frame: their sections are drawn on
 * their own); Y1 the checklist and the 2-minute screen-off test on Settings > Permissions (waiting, running, passed,
 * failed, not finished); W14 the coverage report on Settings > Band and data (made, reading, failed); and 200 % text.
 * Made-up values only.
 */
internal object RelySamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    val now: Long = Sample.now.toEpochMilli()
    private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    fun ui(rely: RelyUi, recording: Boolean = false, base: UiState = CS.ui): UiState =
        base.copy(recording = recording, out = base.out.copy(rely = rely))

    val picked = PickedUp(now - 25 * 60_000L, now - 23 * 60_000L, 80, 1)
    val closed = ClosedRec(now - 3 * 3600_000L, now - 3 * 3600_000L - 42 * 60_000L, 3_240.0, 400)

    val mixed = RelyChecks(battery = false, notify = true, btOn = true, btAllowed = true, exact = false, dnd = true)
    val good = RelyChecks(battery = true, notify = true, btOn = true, btAllowed = true, exact = true, dnd = false)

    val results = listOf(
        TestResult(now - 3 * 86_400_000L, Verdict.INCOMPLETE, 30, 1, 0, true, "The screen came on after 30 s: run it again and leave the phone until the 2 minutes are up."),
        TestResult(now - 2 * 86_400_000L, Verdict.PASS, 120, 2, 0, true, "2 min with the screen off; the longest gap between readings was 2 s."),
        TestResult(now - 50 * 60_000L, Verdict.FAIL, 120, 74, 0, true, "Readings stopped after 46 s with the screen off: battery optimisation is on for Air Live."),
    )

    /** 7 made-up days: heart rate a minute, steps every 15 minutes, a night each, resting heart rate and HRV once a day. */
    val report: CovReport by lazy {
        val first = today.minusDays(6)
        val heart = ArrayList<Long>()
        val steps = ArrayList<Long>()
        val rest = ArrayList<Long>()
        val hrv = ArrayList<Long>()
        val sleeps = ArrayList<Pair<Long, Long>>()
        for (b in 0..6) {
            val d = first.plusDays(b.toLong())
            for (m in 0 until 1440) {
                val t = at(d, 0) + m * 60_000L
                if (t > now) break
                if (b == 4 && m in 600 until 790) continue // the band off for a while
                heart += t
                if (m % 15 == 0 && m in 420 until 1320) steps += t
            }
            if (at(d, 6) <= now) { rest += at(d, 6); hrv += at(d, 5) }
            if (at(d, 7) <= now) sleeps += at(d.minusDays(1), 23) to at(d, 7)
        }
        Coverage.build(
            listOf(
                CovIn("Heart rate", true, true, heart, 1_310),
                CovIn("Resting heart rate", true, true, rest, rest.size),
                CovIn("Heart rate variability", true, true, hrv, hrv.size),
                CovIn("Oxygen (SpO2)", true),
                CovIn("Skin temperature", false),
                CovIn("Sleep sessions", true, true, sleeps.map { it.first }, sleeps.size),
                CovIn("Steps", true, true, steps, steps.size, others = 40),
                CovIn("VO2 max", true),
                CovIn("Speed", true, available = false),
            ),
            sleeps, emptyList(), CovMeta("4.6", 35, "band.app.example", now, zone),
        )
    }
}

class ClearReliableShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // ------------------------------------------------------------ Y2

    @Test fun recordHealthy() = paparazzi.pingBoth(RelySamples.ui(RelyUi(cpAt = RelySamples.now - 1_000, picked = RelySamples.picked), recording = true), "Record a route") { RecordHealth(it) }

    @Test fun recordLate() = paparazzi.pingShot("light", false, RelySamples.ui(RelyUi(cpAt = RelySamples.now - 12_000), recording = true), "Record a route") { RecordHealth(it) }

    @Test fun recordStopped() = paparazzi.pingShot("dark", true, RelySamples.ui(RelyUi(cpAt = RelySamples.now - 130_000), recording = true), "Record a route") { RecordHealth(it) }

    @Test fun recordStarting() = paparazzi.pingShot("light", false, RelySamples.ui(RelyUi(), recording = true), "Record a route") { RecordHealth(it) }

    @Test fun recordClosed() = paparazzi.pingBoth(RelySamples.ui(RelyUi(closed = RelySamples.closed)), "Record a route") { RecordHealth(it) }

    /** Where it sits: under the Stop button on Record a route. */
    @Test fun recordRouteScreen() = paparazzi.clearShot("light", false,
        RelySamples.ui(RelyUi(cpAt = RelySamples.now - 1_000, picked = RelySamples.picked), recording = true), tab = 2, stack = listOf("record"))

    // ------------------------------------------------------------ Y1

    /** Two checks not ready, Do Not Disturb on, the newest test failed, two older ones. */
    @Test fun checklistFailed() = paparazzi.pingBoth(RelySamples.ui(RelyUi(checks = RelySamples.mixed, results = RelySamples.results)), "Permissions") { ReliabilitySection(it) }

    @Test fun checklistReading() = paparazzi.pingShot("light", false, RelySamples.ui(RelyUi()), "Permissions") { ReliabilitySection(it) }

    @Test fun checklistAllReadyPassed() = paparazzi.pingShot("light", false,
        RelySamples.ui(RelyUi(checks = RelySamples.good, results = RelySamples.results.take(2))), "Permissions") { ReliabilitySection(it) }

    @Test fun testWaiting() = paparazzi.pingShot("light", false,
        RelySamples.ui(RelyUi(checks = RelySamples.good, test = ScreenTest(RelySamples.now - 7_000))), "Permissions") { ReliabilitySection(it) }

    @Test fun testRunning() = paparazzi.pingShot("dark", true,
        RelySamples.ui(RelyUi(checks = RelySamples.good, test = ScreenTest(RelySamples.now - 60_000, offAt = RelySamples.now - 48_000))), "Permissions") { ReliabilitySection(it) }

    @Test fun testNeedsTheBand() = paparazzi.pingShot("light", false,
        RelySamples.ui(RelyUi(checks = RelySamples.good, testNote = "Link the band and wait for its heart rate first: the test checks that readings keep coming with the screen off.")),
        "Permissions") { ReliabilitySection(it) }

    // ------------------------------------------------------------ W14

    @Test fun coverageReport() = paparazzi.pingBoth(RelySamples.ui(RelyUi(cover = CoverUi(report = RelySamples.report, copied = true))), "Band and data") { CoverageSection(it) }

    @Test fun coverageNotMade() = paparazzi.pingShot("light", false, RelySamples.ui(RelyUi()), "Band and data") { CoverageSection(it) }

    @Test fun coverageReading() = paparazzi.pingShot("dark", true, RelySamples.ui(RelyUi(cover = CoverUi(busy = true))), "Band and data") { CoverageSection(it) }

    @Test fun coverageFailed() = paparazzi.pingShot("light", false, RelySamples.ui(RelyUi(cover = CoverUi(error = "Health Connect is not available on this phone"))), "Band and data") { CoverageSection(it) }
}

/** The checklist, the test result and the coverage report at 200 % text. */
class ClearReliableBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun checklistBigText() = paparazzi.pingShot("light", false,
        RelySamples.ui(RelyUi(checks = RelySamples.mixed, results = RelySamples.results)), "Permissions") { ReliabilitySection(it) }

    @Test fun coverageBigText() = paparazzi.pingShot("dark", true, RelySamples.ui(RelyUi(cover = CoverUi(report = RelySamples.report))), "Band and data") { CoverageSection(it) }

    @Test fun recordBigText() = paparazzi.pingShot("light", false,
        RelySamples.ui(RelyUi(cpAt = RelySamples.now - 12_000, picked = RelySamples.picked), recording = true), "Record a route") { RecordHealth(it) }
}
