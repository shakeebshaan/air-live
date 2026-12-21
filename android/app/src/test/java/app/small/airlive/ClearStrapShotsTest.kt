package app.small.airlive

import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.11 fork S renders: I3 the external heart strap (its Band and data section, its screen before pairing, while looking,
 * linked with live beat gaps, HRV now and band against strap, a finished comparison, paired but away) and O7 your best
 * breathing pace (before: strap, band, no smoothing check, smoothed; running; the result; too few readings), plus the
 * breathing coach at a kept pace. Made-up values only: invented beat gaps, heart rates, devices and addresses.
 */
internal object StrapSamples {
    val now: Long = Sample.now.toEpochMilli()
    private const val DAY = 86_400_000L
    private const val MIN = 60_000L
    val dev = StrapDev("00:11:22:33:44:55", "Chest strap")

    /** Two minutes of made-up beat gaps: about 64 bpm, rising and falling with the breath, one extra beat. */
    val beats: List<StrapBeat> = run {
        val out = ArrayList<StrapBeat>()
        var t = now - 120_000L
        var i = 0
        while (t < now - 1_000L) {
            val g = if (i == 110) 470 else (930 + 45 * sin(2 * PI * i / 9.0) + (i % 3) * 6).roundToInt()
            t += g
            out += StrapBeat(t, g)
            i++
        }
        out
    }

    val none = StrapUi(ready = true)
    val looking = StrapUi(ready = true, scanning = true, found = listOf(StrapSeen("00:11:22:33:44:55", "Chest strap", -58), StrapSeen("00:11:22:33:44:66", "Arm band", -77)))
    val linked = StrapUi(ready = true, paired = dev, linked = true, bpm = 64, contact = true, at = now - 600, beats = beats, battery = 80)
    val comparing = linked.copy(compareFrom = now - 3 * MIN, agree = AgreeSum(176, 1.6, 94.3))
    val compared = linked.copy(agree = AgreeSum(412, 2.3, 88.6))
    val away = StrapUi(ready = true, paired = dev, connecting = true, status = "Allow Bluetooth for Air Live to link the strap: tap Find a strap and allow it.")

    private val agreeKept = listOf(
        LabResult(now - 9 * DAY, Strap.AGREE_KEY, 91.2, "mean difference 2.0 bpm; 640 seconds compared"),
        LabResult(now - 2 * MIN, Strap.AGREE_KEY, 88.6, "mean difference 2.3 bpm; 412 seconds compared"),
    )
    private val repeatOk = LabResult(now - 3 * DAY, "lab.repeat", 12.0, "58 values; biggest step 4 bpm; 118 readings")
    private val repeatSmooth = LabResult(now - 3 * DAY, "lab.repeat", 68.0, "21 values; biggest step 9 bpm; 117 readings")

    fun ui(strap: StrapUi, lab: LabUi = LabUi(), band: Boolean = true): UiState =
        CS.ui.copy(bpm = if (band) 66 else null, connected = band, hrStaleS = 0, lab = lab, out = OutUi(strap = strap))

    val sectionNone = ui(none)
    val sectionLinked = ui(linked)
    val screenNone = ui(none)
    val screenLooking = ui(looking)
    val screenLinked = ui(comparing)
    val screenCompared = ui(compared, LabUi(results = agreeKept))
    val screenAway = ui(away, band = false)

    // ---- O7

    private val avgDone = listOf(4.1, 5.2, 6.8, 7.9, 7.1, 5.6)
    /** One pace of made-up heart rate, a value a second, rising and falling with each breath of [pace]. */
    private fun line(pace: Double, secs: Int, amp: Double): List<Int?> =
        List(secs) { s -> if (s % 37 == 36) null else (66 + amp * sin(2 * PI * (s + 0.5) / (60.0 / pace))).roundToInt() }

    private val kept = LabResult(now, Pace.KEY, 5.5, "swing 7 a minute 4.1 bpm; 6.5 a minute 5.2 bpm; 6 a minute 6.8 bpm; 5.5 a minute 7.9 bpm; 5 a minute 7.1 bpm; 4.5 a minute 5.6 bpm; from the band's live readings")
    private val older = LabResult(now - 12 * DAY, Pace.KEY, 6.0, "swing 7 a minute 3.9 bpm; from the strap's beat gaps")

    val introStrap = ui(linked)
    val introBand = ui(none, LabUi(results = listOf(repeatOk, older)))
    val introNoCheck = ui(none)
    val introSmoothed = ui(none, LabUi(results = listOf(repeatSmooth)))

    val running = ui(linked, LabUi(
        run = PaceRun(t0 = now - 290_000L, secs = 290, src = PaceSrc.STRAP, bpm = 66, idx = 2, avg = listOf(4.1, 5.2, null, null, null, null),
            counted = listOf(13, 12, 0, 0, 0, 0), trace = line(6.0, 50, 4.0)),
        running = true, results = listOf(repeatOk),
    ))
    val done = ui(none, LabUi(
        run = PaceRun(t0 = now - 720_000L, secs = 720, src = PaceSrc.BAND, bpm = 64, idx = 3, avg = avgDone, counted = listOf(13, 12, 11, 10, 9, 8),
            trace = line(5.5, 120, 4.4), best = 3, done = true),
        results = listOf(repeatOk, older, kept), justKept = listOf(kept),
    ))
    val tooFew = ui(none, LabUi(
        run = PaceRun(t0 = now - 720_000L, secs = 720, src = PaceSrc.BAND, bpm = 64, idx = 5, avg = listOf(4.1, 5.2, 6.8, 7.9, null, 5.6),
            counted = listOf(13, 12, 11, 10, 2, 8), trace = line(4.5, 120, 3.0), done = true,
            problem = "Too few readings at 5 breaths a minute: nothing kept. Keep the band on and linked, and try again."),
        results = listOf(repeatOk, older),
    ))
    val coachOwnPace = ui(none, LabUi(results = listOf(repeatOk, kept), prefs = mapOf(BreathTest.PACE_PREF to "5.5")))
}

class ClearStrapShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val strap = listOf("settings-data", X411.ROUTE + "strap")
    private val pace = listOf("tests", "test:pace")

    // I3
    @Test fun sectionNotPaired() = paparazzi.afterAlone(StrapSamples.sectionNone, "Band and data") { StrapSection(it) }
    @Test fun sectionLinked() = paparazzi.afterAlone(StrapSamples.sectionLinked, "Band and data") { StrapSection(it) }
    @Test fun strapNotPaired() = paparazzi.both(StrapSamples.screenNone, tab = 4, stack = strap)
    @Test fun strapLooking() = paparazzi.both(StrapSamples.screenLooking, tab = 4, stack = strap)
    @Test fun strapLinkedComparing() = paparazzi.both(StrapSamples.screenLinked, tab = 4, stack = strap)
    @Test fun strapCompared() = paparazzi.both(StrapSamples.screenCompared, tab = 4, stack = strap)
    @Test fun strapPairedAway() = paparazzi.both(StrapSamples.screenAway, tab = 4, stack = strap)

    // O7
    @Test fun paceIntroStrap() = paparazzi.both(StrapSamples.introStrap, tab = 1, stack = pace)
    @Test fun paceIntroBand() = paparazzi.both(StrapSamples.introBand, tab = 1, stack = pace)
    @Test fun paceIntroNoCheck() = paparazzi.both(StrapSamples.introNoCheck, tab = 1, stack = pace)
    @Test fun paceIntroSmoothed() = paparazzi.both(StrapSamples.introSmoothed, tab = 1, stack = pace)
    @Test fun paceRunning() = paparazzi.both(StrapSamples.running, tab = 1, stack = pace)
    @Test fun paceResult() = paparazzi.both(StrapSamples.done, tab = 1, stack = pace)
    @Test fun paceTooFew() = paparazzi.both(StrapSamples.tooFew, tab = 1, stack = pace)
    @Test fun coachAtKeptPace() = paparazzi.both(StrapSamples.coachOwnPace, tab = 1, stack = listOf("tests", "test:breathe"))
}
