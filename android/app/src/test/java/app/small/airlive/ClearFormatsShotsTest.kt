package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.14 fork C renders: Z6 the Open formats section (as it opens, a last export, writing, a failed save) and what each format
 * holds; Z7 the masked digest (30 days, groups kept out, a year, being made, no kept day); Z8 the never-send switches and
 * Approve each request in Settings > AI insights, What is sent with groups kept out, Ask your data with a held request and
 * a dropped one, the approval sheet, the AI card and Explain this number while held or kept out, and the zero-network
 * build's AI screens; light and dark. Made-up values only (the 4.1b sample, Sample34).
 */
internal object TFm {
    private const val MODEL = TAi.MODEL
    private val now = Sample.now.toEpochMilli()
    val keptOut = setOf("heart", "weight")

    val input = AiInput(Sample34.today, Sample34.zone, Sample34.days, Sample34.scores)

    /** [st] with these outside-hub switches on ("1"). */
    fun on(st: UiState, vararg keys: String): UiState = st.copy(out = st.out.copy(prefs = st.out.prefs + keys.associateWith { "1" }))
    private fun offKeys(ids: Set<String>) = ids.map { AiGroups.pref(it) }.toTypedArray()
    private fun fm(f: FormatsUi, st: UiState = CS.ui): UiState = st.copy(out = st.out.copy(formats = f))

    // ---------------------------------------------------------------- Z6
    private val last = OpenLast(
        now - 26 * 3_600_000L, OpenFmt.CSV, OpenSpan.YEAR,
        OpenExport.name(OpenFmt.CSV, OpenSpan.YEAR, java.time.Instant.ofEpochMilli(now - 26 * 3_600_000L), Sample34.zone),
        "Downloads > Air Live", 38_400_000L, 365, 352, 352L * 940,
    )
    val section: UiState = fm(FormatsUi(ready = true))
    val sectionLast: UiState = fm(FormatsUi(ready = true, last = last)).let {
        it.copy(out = it.out.copy(prefs = it.out.prefs + mapOf("z6.fmt" to OpenFmt.CSV.key, "z6.span" to OpenSpan.YEAR.key)))
    }
    val sectionRunning: UiState = fm(FormatsUi(ready = true, running = OpenFmt.NDJSON, done = 140, all = 365, last = last)).let {
        it.copy(out = it.out.copy(prefs = it.out.prefs + mapOf("z6.fmt" to OpenFmt.NDJSON.key, "z6.span" to OpenSpan.YEAR.key)))
    }
    val sectionError: UiState = fm(FormatsUi(ready = true, last = last, error = "The export could not be saved: no space left on the phone"))

    // ---------------------------------------------------------------- Z7
    val digest30: UiState = fm(FormatsUi(ready = true, digest = Digest.build(input, 30), digestDays = 30))
    val digestOff: UiState = on(fm(FormatsUi(ready = true, digest = Digest.build(input, 30, keptOut), digestDays = 30)), *offKeys(keptOut))
    val digestYear: UiState = fm(FormatsUi(ready = true, digest = Digest.build(input, 365), digestDays = 365))
    val digestBusy: UiState = fm(FormatsUi(ready = true, digestBusy = true, digestDays = 90))
    val digestEmpty: UiState = fm(FormatsUi(ready = true, digestDays = 30,
        digest = Digest.build(AiInput(Sample34.today, Sample34.zone, emptyList(), emptyMap()), 30)))

    // ---------------------------------------------------------------- Z8
    private val week = AiQ.Preset(AiQuestions.WEEK)
    private val today = AiQ.Preset(AiQuestions.TODAY)
    private val weekOff = AiRun.preview(week, input, MODEL, keptOut)
    private val todayOff = AiRun.preview(today, input, MODEL, keptOut)

    private fun held(q: AiQ, p: Pair<J.Obj, String>, agoMin: Int) =
        AiHeld(now - agoMin * 60_000L, q.key, q.text, MODEL, Json.write(p.first, 2), p.second, now - agoMin * 60_000L)

    /** Heart and Weight kept out, Approve each request on; the preview already without them. */
    private val aiOff: AiUi = TAi.saved.ai.copy(previewData = Json.write(weekOff.first, 2), previewBody = weekOff.second)
    val settings: UiState = on(TAi.saved.copy(ai = aiOff), *offKeys(keptOut), AiGroups.APPROVE)
    val askHeld: UiState = on(TAi.saved.copy(ai = aiOff.copy(
        held = listOf(held(week, weekOff, 2)),
        errors = mapOf(AiQuestions.RECOVERY to AiError.NotApproved.text),
    )), *offKeys(keptOut), AiGroups.APPROVE)
    val todayHeld: UiState = on(TAi.saved.copy(ai = aiOff.copy(held = listOf(held(today, todayOff, 4)))), *offKeys(keptOut), AiGroups.APPROVE)
    val explainOut: UiState = on(TAi.explainBefore, *offKeys(keptOut))
    val offline: UiState = TAi.saved
}

class ClearFormatsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val ai = listOf("settings", "settings-ai")

    // Z6
    @Test fun exportSection() = paparazzi.fmAlone(TFm.section) { OpenExportSection(it) }
    @Test fun exportSectionLast() = paparazzi.fmAlone(TFm.sectionLast) { OpenExportSection(it) }
    @Test fun exportSectionWriting() = paparazzi.fmAlone(TFm.sectionRunning) { OpenExportSection(it) }
    @Test fun exportSectionError() = paparazzi.fmAlone(TFm.sectionError) { OpenExportSection(it) }
    @Test fun whatEachFormatHolds() { paparazzi.frame(7_000); paparazzi.both(TFm.section, stack = listOf("settings", "settings-data", X414.ROUTE + "formats")) }

    // Z7
    @Test fun digest30Days() = paparazzi.both(TFm.digest30, stack = listOf(X414.ROUTE + "digest"))
    @Test fun digestGroupsKeptOutWithItsRules() { paparazzi.frame(7_600); paparazzi.fmScreen(TFm.digestOff) { DigestScreen(it, rulesOpen = true) } }
    @Test fun digestAYear() = paparazzi.both(TFm.digestYear, stack = listOf(X414.ROUTE + "digest"))
    @Test fun digestBeingMade() = paparazzi.both(TFm.digestBusy, stack = listOf(X414.ROUTE + "digest"))
    @Test fun digestNoKeptDay() = paparazzi.both(TFm.digestEmpty, stack = listOf(X414.ROUTE + "digest"))

    // Z8
    @Test fun aiSettingsNeverSend() { paparazzi.frame(7_600); paparazzi.both(TFm.settings, stack = ai) }
    @Test fun whatIsSentKeptOut() = paparazzi.both(TFm.settings, stack = ai + "ai-sent")
    @Test fun askHeldAndDropped() = paparazzi.both(TFm.askHeld, stack = listOf("ai"))
    @Test fun approvalSheet() = paparazzi.fmLayer(TFm.askHeld)
    @Test fun todayCardHeld() = paparazzi.fmAlone(TFm.todayHeld, "Today") { AiTodayCard(it) }
    @Test fun explainKeptOut() = paparazzi.both(TFm.explainOut, stack = listOf("number:rest"))
    @Test fun aiSettingsZeroNetwork() = paparazzi.fmScreen(TFm.offline) { AiSettingsScreen(it, net = false) }
    @Test fun askZeroNetwork() = paparazzi.fmScreen(TFm.offline) { AiAskScreen(it, net = false) }
}

/** The app's locals for a part drawn outside ClearApp: still, the sample's clock, the theme's darkness, the state. */
@Composable
internal fun FmLocals(st: UiState, dark: Boolean, content: @Composable BoxScope.() -> Unit) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
            Box(Modifier.fillMaxSize().background(air.bg)) { content() }
        }
    }
}

/** A taller frame for a long screen (all of it in one image). */
internal fun Paparazzi.frame(height: Int, fontScale: Float = 1f) = unsafeUpdateConfig(clearDevice(tall = true, fontScale).copy(screenHeight = height))

/** A section or card in a detail screen of its own, light then dark. */
internal fun Paparazzi.fmAlone(st: UiState, title: String = "Band and data", part: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        FmLocals(st, dark) { DetailScreen(title, null) { part(st) } }
    }
}

/** A whole screen called with its parameters (the zero-network branch), light then dark. */
internal fun Paparazzi.fmScreen(st: UiState, screen: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") { FmLocals(st, dark) { screen(st) } }
}

/** Ask your data with the approval sheet open over it, as ClearApp's root layer shows it. */
internal fun Paparazzi.fmLayer(st: UiState) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        FmLocals(st, dark) { AiAskScreen(st); AiApproveLayer(st) }
    }
}
