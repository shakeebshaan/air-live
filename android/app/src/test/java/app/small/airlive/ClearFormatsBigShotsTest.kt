package app.small.airlive

import org.junit.Rule
import org.junit.Test

/* 4.14 fork C at 200 % text: the Open formats section, the masked digest, the never-send switches and the approval sheet. */
class ClearFormatsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun exportSectionLast() { paparazzi.frame(6_000, 2f); paparazzi.fmAlone(TFm.sectionLast) { OpenExportSection(it) } }
    @Test fun digest30Days() { paparazzi.frame(9_000, 2f); paparazzi.both(TFm.digest30, stack = listOf(X414.ROUTE + "digest")) }
    @Test fun aiSettingsNeverSend() { paparazzi.frame(15_000, 2f); paparazzi.both(TFm.settings, stack = listOf("settings", "settings-ai")) }
    @Test fun approvalSheet() = paparazzi.fmLayer(TFm.askHeld)
}
