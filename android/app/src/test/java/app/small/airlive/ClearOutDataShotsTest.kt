package app.small.airlive

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.3 fork DATA renders: H11 share cards (the screen on today, the week and a workout; the three posters full size),
 * I5 NFC tags (ready, waiting for a tag, written, no NFC), and the sections on Outside the app and Band and data (H12
 * export, H19 Health Connect write-back) in their states. Made-up data only (ClearSample.kt; the run starts at the
 * invented test origin).
 */

internal object OD {
    fun st(prefs: Map<String, String> = emptyMap(), data: DataOutUi = DataOutUi(nfc = NfcUi(has = true, enabled = true))): UiState =
        CS.ui.copy(out = OutUi(prefs = prefs, data = data))

    /** 9 Dec-style "last export" an hour before the sample's now. */
    private val lastAt = Sample.now.toEpochMilli() - 3_600_000L
    val exported = DataOutUi(
        export = ExportUi(lastAt = lastAt, lastName = "airlive-export-2026-12-06-1830.zip", files = 412, bytes = 3_480_000, where = "Downloads > Air Live", skipped = 5),
        hc = HcWriteUi(granted = true, recordings = 2, breaths = 3, lastAt = lastAt),
        nfc = NfcUi(has = true, enabled = true),
    )
    val trouble = DataOutUi(
        export = ExportUi(running = true, error = "The export could not be saved: Downloads refused the file"),
        hc = HcWriteUi(granted = false, mindful = false),
        nfc = NfcUi(has = true, enabled = false),
    )
}

/** A part of a screen on the screen's ground (sections spaced 24 dp apart, as DetailScreen stacks them). */
internal fun Paparazzi.outPart(name: String, dark: Boolean, st: UiState, content: @Composable () -> Unit) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
            Box(Modifier.fillMaxSize().background(air.bg).padding(16.dp)) { Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { content() } }
        }
    }
}

class ClearOutDataShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun screen(st: UiState, id: String) = paparazzi.both(st, stack = listOf(id))

    private fun parts(st: UiState) {
        for (dark in listOf(false, true)) paparazzi.outPart(if (dark) "dark" else "light", dark, st) {
            DataShareSection(st)
            DataOutSection(st)
        }
    }

    private fun poster(p: Poster) {
        for (dark in listOf(false, true)) paparazzi.outPart(if (dark) "dark" else "light", dark, OD.st()) {
            val ctx = LocalContext.current
            val img = PosterDraw.bitmap(p, dark, PosterDraw.Fonts.of(ctx)).asImageBitmap()
            Image(img, null, Modifier.fillMaxWidth().aspectRatio(PosterDraw.W.toFloat() / PosterDraw.H))
        }
    }

    @Test fun shareToday() = screen(OD.st(), "out:data/share")
    @Test fun shareWeek() = screen(OD.st(mapOf("h11.kind" to "WEEK")), "out:data/share")
    @Test fun shareWorkout() = screen(OD.st(mapOf("h11.kind" to "WORKOUT")), "out:data/share")

    @Test fun posterToday() = poster(Posters.today(CS.ui, SampleHeart.today))
    @Test fun posterWeek() = poster(Posters.week(CS.ui.insight?.year.orEmpty(), SampleHeart.today))
    @Test fun posterWorkout() = CS.ui.sessions.first { it.start == CS.ui.shownSession }.let { m ->
        poster(Posters.workout(m, CS.ui.track, CS.ui.zones, sampleClock.zone, "Run"))
    }

    @Test fun nfcReady() = screen(OD.st(), "out:data/nfc")
    @Test fun nfcWaiting() = screen(OD.st(data = DataOutUi(nfc = NfcUi(has = true, enabled = true, writing = TagDo.BEDTIME))), "out:data/nfc")
    @Test fun nfcWritten() = screen(OD.st(data = DataOutUi(nfc = NfcUi(has = true, enabled = true, ok = true, result = "Tag written: Bedtime. Tap the phone on it to start."))), "out:data/nfc")
    @Test fun nfcNone() = screen(OD.st(data = DataOutUi(nfc = NfcUi(has = false, enabled = false))), "out:data/nfc")

    @Test fun sectionsExported() = parts(OD.st(mapOf("h12.night" to "1", "h19.on" to "1"), OD.exported))
    @Test fun sectionsFirstTime() = parts(OD.st())
    @Test fun sectionsTrouble() = parts(OD.st(mapOf("h19.on" to "1"), OD.trouble))
}

class ClearOutDataLargeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun shareTodayLargeText() = paparazzi.both(OD.st(), stack = listOf("out:data/share"))
    @Test fun sectionsLargeText() {
        val st = OD.st(mapOf("h12.night" to "1", "h19.on" to "1"), OD.exported)
        // the busier section only (switches, a value, two notes), so all of it fits the tall device at 2x
        for (dark in listOf(false, true)) paparazzi.outPart(if (dark) "dark" else "light", dark, st) { DataOutSection(st) }
    }
}
