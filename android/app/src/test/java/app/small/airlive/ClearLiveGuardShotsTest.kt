package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * 4.6 fork L renders: the Simulated banner (Y6) over Today and Heart now, the Band sheet's stops and causes (Y4) and
 * dropped readings (W13), Settings > Band and data's audit (W1: agree, apart, thin, not checked), glitch filter (W13)
 * and simulated source (Y6), Heart now's stretches (Y3). Made-up values only, laid around the sample's own "now".
 */
private val now = Sample.now.toEpochMilli()
private const val MIN = 60_000L
private const val HOUR = 3_600_000L

internal object GuardSamples {
    fun ui(g: GuardUi, base: UiState = CS.ui): UiState = base.copy(out = base.out.copy(guard = g))

    val drops = listOf(
        Glitch(now - 4 * MIN - 13_000L, 188, 71, 73),
        Glitch(now - 52 * MIN, 31, 64, 66),
        Glitch(now - 3 * HOUR, 176, 82, null),
    )

    private fun worst(vararg g: Triple<Long, Int, Int>) = g.map { AuditMin(it.first, it.second, it.third) }

    val agree = Audit(
        shared = 412, within2 = 357, meanGap = 0.6, meanAbs = 1.4, smooth = 0.62, steps = 380,
        worst = worst(Triple(now - 26 * HOUR, 98, 86), Triple(now - 50 * HOUR, 121, 111), Triple(now - 3 * HOUR, 77, 69), Triple(now - 75 * HOUR, 64, 57), Triple(now - 5 * HOUR, 90, 84)),
        liveMin = 455, syncedMin = 4_120, days = 4,
    )
    val apart = Audit(
        shared = 318, within2 = 102, meanGap = -5.8, meanAbs = 6.3, smooth = 0.41, steps = 290,
        worst = worst(Triple(now - 2 * HOUR, 82, 101), Triple(now - 28 * HOUR, 70, 88), Triple(now - 4 * HOUR, 75, 91), Triple(now - 29 * HOUR, 88, 103), Triple(now - 52 * HOUR, 66, 80)),
        liveMin = 330, syncedMin = 3_900, days = 3,
    )
    val thin = Audit(37, 30, 0.4, 1.1, null, 20, emptyList(), 52, 3_300, 1)

    private fun s(from: Long, to: Long, src: HrSrc) = Stretch(from, to, src)

    /** Today since 06:10: live, a dropped link the sync filled, live again, a fresh hole not synced yet. */
    val today = Heal(
        now - 13 * HOUR - 20 * MIN, now,
        listOf(
            s(now - 13 * HOUR - 20 * MIN, now - 9 * HOUR, HrSrc.LIVE), s(now - 9 * HOUR, now - 8 * HOUR - 23 * MIN, HrSrc.SYNCED),
            s(now - 8 * HOUR - 23 * MIN, now - 4 * HOUR, HrSrc.LIVE), s(now - 4 * HOUR, now - 3 * HOUR - 51 * MIN, HrSrc.SYNCED),
            s(now - 3 * HOUR - 51 * MIN, now - 41 * MIN, HrSrc.LIVE), s(now - 41 * MIN, now - 22 * MIN, HrSrc.SYNCED),
            s(now - 22 * MIN, now - 14 * MIN, HrSrc.LIVE), s(now - 14 * MIN, now, HrSrc.NONE),
        ),
        liveMin = 685, syncedMin = 65, healed = 65, noneMin = 14,
    )
    val session = Heal(
        now - 98 * MIN, now - 38 * MIN,
        listOf(s(now - 98 * MIN, now - 69 * MIN, HrSrc.LIVE), s(now - 69 * MIN, now - 63 * MIN, HrSrc.SYNCED), s(now - 63 * MIN, now - 38 * MIN, HrSrc.LIVE)),
        liveMin = 54, syncedMin = 6, healed = 6, noneMin = 0,
    )

    val dropouts = listOf(
        Dropout(now - 27 * HOUR, now - 26 * HOUR - 31 * MIN, DropKind.SILENT, false, Cause.SHARING_OFF, 29, 27, 4, true),
        Dropout(now - 5 * HOUR, now - 4 * HOUR - 12 * MIN, DropKind.LINK, false, Cause.OFF_WRIST, 48, 0, 0, true),
        Dropout(now - 3 * HOUR, now - 3 * HOUR + 2 * MIN, DropKind.LINK, true, null, 0, 0, 0, true),
        Dropout(now - 2 * HOUR, now - HOUR - 41 * MIN, DropKind.LINK, true, Cause.OUT_OF_RANGE, 19, 19, 7, true),
        Dropout(now - 14 * MIN, null, DropKind.LINK, true),
    )

    val full = GuardUi(
        ready = true, dropsToday = 3, lastDrops = drops, drops7 = 11, audit = agree, auditAt = now - 3 * MIN,
        today = today, session = session, dropouts = dropouts,
    )

    /** The band off the phone: the open stop shows on the chip and the sheet. */
    val off: UiState get() = ui(full, CS.ui.copy(connected = false, bpm = null))
}

class ClearLiveGuardShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun simBannerToday() = paparazzi.both(GuardSamples.ui(GuardUi(ready = true, sim = true, simPattern = SimPattern.CLIMB)))

    @Test fun simHeartNow() = paparazzi.clearShot("light", false, GuardSamples.ui(GuardSamples.full.copy(sim = true)), stack = listOf("live"))

    @Test fun bandSheet() = paparazzi.both(GuardSamples.off, sheet = "band")

    @Test fun bandTrustSimulated() = paparazzi.pingShot("dark", true, GuardSamples.ui(GuardSamples.full.copy(sim = true, dropouts = emptyList(), dropsToday = 0)), "Fitbit Air") { BandTrustSection(it) }

    @Test fun liveCheck() = paparazzi.pingBoth(GuardSamples.ui(GuardSamples.full), "Band and data") { LiveCheckSection(it) }

    @Test fun liveCheckApartSimulated() = paparazzi.pingShot("dark", true,
        GuardSamples.ui(GuardSamples.full.copy(audit = GuardSamples.apart, sim = true, simPattern = SimPattern.DROP)), "Band and data") { LiveCheckSection(it) }

    @Test fun liveCheckThin() = paparazzi.pingShot("light", false,
        GuardSamples.ui(GuardUi(ready = true, audit = GuardSamples.thin, auditAt = now - MIN)), "Band and data") { LiveCheckSection(it) }

    @Test fun liveCheckNotYet() = paparazzi.pingShot("light", false, GuardSamples.ui(GuardUi(ready = true)), "Band and data") { LiveCheckSection(it) }

    @Test fun liveTrust() = paparazzi.pingBoth(GuardSamples.ui(GuardSamples.full), "Heart now") { LiveTrustSection(it) }

    @Test fun liveTrustNoLiveToday() = paparazzi.pingShot("light", false, GuardSamples.ui(GuardUi(ready = true)), "Heart now") { LiveTrustSection(it) }
}

/** The audit, filter and simulated source, and the Band sheet's stops, at 200 % text. */
class ClearLiveGuardBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun liveCheckBigText() = paparazzi.pingShot("light", false, GuardSamples.ui(GuardSamples.full), "Band and data") { LiveCheckSection(it) }

    @Test fun bandTrustBigText() = paparazzi.pingShot("dark", true, GuardSamples.off, "Fitbit Air") { BandTrustSection(it) }
}
