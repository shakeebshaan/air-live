package app.small.airlive

import org.junit.After
import org.junit.Rule
import org.junit.Test

/** 4.14 fork B at 200 % text: Network requests (the section), the ledger, one kind's lines, check this copy, push to your server. */
class ClearNetBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @After fun online() { NetGate.testOn = null }

    private fun route(vararg id: String) = listOf("settings", "settings-privacy") + id.map { X414.ROUTE + it }

    @Test fun sectionBigText() = paparazzi.afterAlone(NetSamples.ui(), "Privacy and licences", only = false) { LedgerSection(it) }
    @Test fun ledgerBigText() = paparazzi.clearShot("light", false, NetSamples.ui(), stack = route("ledger"))
    @Test fun linesBigText() = paparazzi.clearShot(
        "dark", true, NetSamples.ui(LedgerUi(ready = true, groups = NetSamples.groups, open = NetSamples.lines)), stack = route("ledger", "ledger/${NetSamples.today}/Map tile"),
    )
    @Test fun verifyBigText() = paparazzi.clearShot(
        "light", false, NetSamples.verify(NetSamples.check.copy(apkSha = NetSamples.APK, apkBytes = 21_480_331)), stack = route("verify"),
    )
    @Test fun pushSectionBigText() = paparazzi.afterAlone(PushSamples.ui(PushSamples.result), "Outside the app", only = true) { PushSection(it) }
    @Test fun pushPreviewBigText() = paparazzi.afterAlone(PushSamples.ui(PushSamples.before), "Your own server", only = false) {
        PushPayloadSection(it.out.push, PushSamples.today)
    }
    @Test fun offlineBigText() {
        NetGate.testOn = false
        paparazzi.afterAlone(NetSamples.ui(LedgerUi(ready = true)), "Privacy and licences", only = false) { LedgerSection(it) }
    }
}
