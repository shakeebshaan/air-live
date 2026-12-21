package app.small.airlive

import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * 4.14 fork B renders: Settings > Privacy and licences > Network requests (Z4 the ledger row, Z3 this build's line, Z5 the way
 * in), the ledger page (days and kinds, empty, a search), one day and kind's lines, check this copy (before, reading the file,
 * with its result), and the zero-network build's lines (Network requests, the ledger, the Google account, the offline map's
 * region list, Going out). The Street map switch's and Today's trail and places' weather lines are not rendered here: the
 * first shows only with the street map on (a render would start tile loads), the second sits below the frame. Made-up
 * requests, hosts and numbers only (tiles at 0, 0 in the ocean).
 */
internal object NetSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = LocalDate.now(sampleClock)
    val y: LocalDate = today.minusDays(1)

    fun at(d: LocalDate, h: Int, m: Int, s: Int = 0): Long = d.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()

    val groups: List<LedgerGroup> = listOf(
        LedgerGroup(today, "Map tile", 214, 0, at(today, 8, 12), at(today, 18, 40)),
        LedgerGroup(today, "Weather", 9, 0, at(today, 7, 0), at(today, 19, 0)),
        LedgerGroup(today, "Forecast", 4, 0, at(today, 6, 30), at(today, 15, 30)),
        LedgerGroup(today, "Google Health", 3, 0, at(today, 9, 5), at(today, 9, 6)),
        LedgerGroup(y, "Map tile", 96, 0, at(y, 17, 2), at(y, 17, 31)),
        LedgerGroup(y, "Weather", 12, 0, at(y, 7, 0), at(y, 19, 0)),
        LedgerGroup(y, "Push to your server", 1, 0, at(y, 8, 14), at(y, 8, 14)),
        LedgerGroup(y, "Offline map download", 1, 0, at(y, 21, 3), at(y, 21, 3)),
        LedgerGroup(today.minusDays(2), "AI question", 2, 0, at(today.minusDays(2), 7, 45), at(today.minusDays(2), 20, 10)),
    )

    private const val UA = "User-Agent header: the app's name and its project page"

    fun tile(i: Int, t: Long, went: Boolean = true) =
        NetLine(t, "Map tile", "GET", "https", "tile.openstreetmap.org", "/15/${16_384 + i % 3}/${16_383 - i / 3}.png", "", UA, went)

    val lines = LedgerLines(today, "Map tile", (0 until 8).map { tile(it, at(today, 18, 40 - it * 3, 12)) }, 206)
    val heldLines = LedgerLines(today, "Map tile", (0 until 3).map { tile(it, at(today, 18, 40 - it, 5), went = false) }, 0)

    val found = LedgerFind("forecast", listOf(
        NetLine(at(today, 15, 30), "Forecast", "GET", "https", "api.open-meteo.com", "/v1/forecast",
            "latitude=0.00&longitude=0.00&hourly=temperature_2m,precipitation_probability,uv_index&forecast_days=1&timezone=auto", "User-Agent header: AirLive"),
        NetLine(at(y, 6, 30), "Forecast", "GET", "https", "api.open-meteo.com", "/v1/forecast",
            "latitude=0.00&longitude=0.00&hourly=temperature_2m,precipitation_probability,uv_index&forecast_days=1&timezone=auto", "User-Agent header: AirLive"),
        NetLine(at(today.minusDays(2), 7, 45), "AI question", "POST", "https", "api.example.org", "/v1/chat/completions", "",
            "JSON: {\"model\":\"made-up-model\",\"messages\":\"the forecast question and the masked days\"}; ${Ledger.KEY_HEADER}"),
    ), 13)

    const val CERT = "5a1f0c3e9d8b7a6f4e2d1c0b9a8f7e6d5c4b3a2918f7e6d5c4b3a2f1e0d9c8b7"
    const val APK = "c0ffee12d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f"

    fun ui(l: LedgerUi = LedgerUi(ready = true, groups = groups), p: PushUi = PushUi(ready = true), prefs: Map<String, String> = emptyMap()): UiState =
        CS.ui.copy(out = CS.ui.out.copy(ledger = l, push = p, prefs = CS.ui.out.prefs + prefs))

    val check = CopyCheck(version = "4.14 (29)", cert = CERT)
    fun verify(c: CopyCheck): UiState = ui(LedgerUi(ready = true, groups = groups, check = c))
}

class ClearLedgerShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun online() { NetGate.testOn = null }

    private val privacy = "Privacy and licences"
    private fun route(vararg id: String) = listOf("settings", "settings-privacy") + id.map { X414.ROUTE + it }

    // Settings > Privacy and licences: the section alone
    @Test fun privacySection() = paparazzi.afterAlone(NetSamples.ui(), privacy) { LedgerSection(it) }
    @Test fun privacySectionEmpty() = paparazzi.afterAlone(NetSamples.ui(LedgerUi(ready = true)), privacy) { LedgerSection(it) }

    // Z4 the ledger page
    @Test fun ledger() = paparazzi.both(NetSamples.ui(), stack = route("ledger"))
    @Test fun ledgerEmpty() = paparazzi.both(NetSamples.ui(LedgerUi(ready = true)), stack = route("ledger"))
    @Test fun ledgerSearch() = paparazzi.both(NetSamples.ui(LedgerUi(ready = true, groups = NetSamples.groups, find = NetSamples.found)), stack = route("ledger"))
    @Test fun ledgerLines() = paparazzi.both(
        NetSamples.ui(LedgerUi(ready = true, groups = NetSamples.groups, open = NetSamples.lines)), stack = route("ledger", "ledger/${NetSamples.today}/Map tile"),
    )

    // Z5 check this copy: before, reading the file, with its result
    @Test fun verifyBefore() = paparazzi.both(NetSamples.verify(NetSamples.check), stack = route("verify"))
    @Test fun verifyRunning() = paparazzi.both(NetSamples.verify(NetSamples.check.copy(apkBusy = true)), stack = route("verify"))
    @Test fun verifyResult() = paparazzi.both(NetSamples.verify(NetSamples.check.copy(apkSha = NetSamples.APK, apkBytes = 21_480_331)), stack = route("verify"))

    // Z3 the zero-network build
    @Test fun privacySectionOffline() {
        NetGate.testOn = false
        paparazzi.afterAlone(NetSamples.ui(LedgerUi(ready = true)), privacy) { LedgerSection(it) }
    }

    @Test fun ledgerOfflineHeldBack() {
        NetGate.testOn = false
        val g = listOf(LedgerGroup(NetSamples.today, "Map tile", 3, 3, NetSamples.at(NetSamples.today, 18, 38, 5), NetSamples.at(NetSamples.today, 18, 40, 5)))
        paparazzi.both(NetSamples.ui(LedgerUi(ready = true, groups = g, open = NetSamples.heldLines)), stack = route("ledger", "ledger/${NetSamples.today}/Map tile"))
    }

    @Test fun ledgerOffline() {
        NetGate.testOn = false
        paparazzi.both(NetSamples.ui(LedgerUi(ready = true)), stack = route("ledger"))
    }

    @Test fun accountOffline() {
        NetGate.testOn = false
        paparazzi.both(NetSamples.ui(), stack = listOf("settings", "settings-account"))
    }

    @Test fun mapPackOffline() {
        NetGate.testOn = false
        paparazzi.both(NetSamples.ui(), tab = 2, stack = listOf(X410.ROUTE + "mappack"))
    }

    @Test fun goingOutOffline() {
        NetGate.testOn = false
        paparazzi.both(PlanSamples.ui(PlanSamples.plans().copy(wx = null)), stack = listOf(Daily.ROUTE + "outdoors")) // no forecast ever comes in
    }
}
