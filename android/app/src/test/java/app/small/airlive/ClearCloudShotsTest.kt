package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 4.4 Settings > Google account renders: not set up, client saved, waiting for Google's page, signed in with the
 * cloud-only readings and backups, a partial consent while reading, an ended sign-in; light and dark, two at 200 % text.
 * Made-up client end, readings and backups only.
 */
internal object CloudShots {
    private val now = Sample.now.toEpochMilli()
    private val today: LocalDate = LocalDate.now(sampleClock)
    private const val H = 3_600_000L
    private const val DAY = 86_400_000L

    private fun d(back: Long, fat: Long?, cardio: Long?, peak: Long?, light: Long, moderate: Long, vigorous: Long, peakS: Long, lightMin: Long, modMin: Long, vigMin: Long, sedH: Double) =
        CloudDay(
            today.minusDays(back), fat, cardio, peak,
            mapOf("LIGHT" to light, "MODERATE" to moderate, "VIGOROUS" to vigorous, "PEAK" to peakS),
            mapOf("LIGHT" to lightMin, "MODERATE" to modMin, "VIGOROUS" to vigMin),
            (sedH * 3600).toLong(),
        )

    val readings = CloudReadings(
        at = now - 25 * 60_000L,
        days = listOf(
            d(6, 10, 14, 0, 5400, 1800, 600, 0, 180, 24, 9, 9.5),
            d(5, 22, 30, 8, 6600, 2700, 1500, 240, 205, 41, 22, 8.2),
            d(4, 6, 0, 0, 3000, 600, 0, 0, 120, 8, 0, 10.4),
            CloudDay(today.minusDays(3)),
            d(2, 18, 24, 4, 6000, 2400, 1200, 120, 196, 33, 16, 8.8),
            d(1, 12, 16, 6, 5100, 1500, 900, 180, 170, 22, 12, 9.1),
            d(0, 4, 0, 0, 1800, 300, 0, 0, 64, 4, 0, 6.0),
        ),
        stride = CloudStride(walkAutoMm = 712, runAutoMm = 1104),
    )

    val backups = listOf(
        DriveFile("f3", "air-live-backup-2026-12-06-0310.zip", 3_420_000, now - 16 * H),
        DriveFile("f2", "air-live-backup-2026-12-05-0305.zip", 3_380_000, now - 16 * H - DAY),
        DriveFile("f1", "air-live-backup-2026-12-04-0312.zip", 3_310_000, now - 16 * H - 2 * DAY),
    )

    fun ui(cloud: CloudUi, prefs: Map<String, String> = emptyMap()): UiState = CS.ui.copy(out = OutUi(prefs = prefs, cloud = cloud))

    val notSetUp = ui(CloudUi())
    val clientSaved = ui(CloudUi(clientEnd = "k3q9"))
    val waiting = ui(CloudUi(clientEnd = "k3q9", waiting = true))
    val signedIn = ui(
        CloudUi(
            clientEnd = "k3q9", signedIn = true, signedAt = now - 2 * DAY, endsAt = now + 5 * DAY, health = true, profile = true, drive = true,
            readings = readings, backups = backups, lastBackupAt = now - 16 * H, lastBackupName = backups[0].name, lastBackupBytes = 3_420_000,
        ),
        mapOf("i4.on" to "1"),
    )
    val partial = ui(CloudUi(clientEnd = "k3q9", signedIn = true, signedAt = now - 10 * 60_000L, endsAt = now + 7 * DAY - 10 * 60_000L, health = true, busy = "Reading from Google…"))
    val ended = ui(CloudUi(clientEnd = "k3q9", error = CloudError.Ended.text))
    val refusedPart = ui(
        CloudUi(
            clientEnd = "k3q9", signedIn = true, signedAt = now - DAY, endsAt = now + 6 * DAY, health = true, profile = true, drive = true,
            readings = readings.copy(stride = null, missing = listOf("time in heart zones: " + CloudError.Refused(403, "Google Health API").text)),
            backups = emptyList(), note = "Signed in to Google.",
        ),
    )
}

class ClearCloudShotsTest {
    // taller than the usual tall frame: the signed-in screen (readings and backups) is long
    @get:Rule val paparazzi: Paparazzi = Paparazzi(deviceConfig = clearDevice(tall = true).copy(screenHeight = 8_800), useDeviceResolution = true)

    private fun screen(st: UiState) = paparazzi.both(st, stack = listOf("settings-account"))

    @Test fun notSetUp() = screen(CloudShots.notSetUp)
    @Test fun clientSaved() = screen(CloudShots.clientSaved)
    @Test fun waiting() = screen(CloudShots.waiting)
    @Test fun signedIn() = screen(CloudShots.signedIn)
    @Test fun partialConsentReading() = screen(CloudShots.partial)
    @Test fun ended() = screen(CloudShots.ended)
    @Test fun refusedPart() = screen(CloudShots.refusedPart)
}

/** 200 % text: signed in, and the setup steps. */
class ClearCloudBigTextShotsTest {
    @get:Rule val paparazzi: Paparazzi = Paparazzi(deviceConfig = clearDevice(tall = true, fontScale = 2f).copy(screenHeight = 15_000), useDeviceResolution = true)

    @Test fun signedIn() = paparazzi.clearShot("light", false, CloudShots.signedIn, 0, listOf("settings-account"))
    @Test fun notSetUp() = paparazzi.clearShot("dark", true, CloudShots.notSetUp, 0, listOf("settings-account"))
}
