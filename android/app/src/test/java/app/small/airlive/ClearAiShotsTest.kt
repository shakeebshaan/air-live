package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/*
 * 4.1b renders: Settings > AI insights (no key, key saved, key refused), What is sent (first time, with sent requests),
 * the AI card on Today, Ask your data (I2), Explain this number on a history view, light and dark, at 100 % and 200 %
 * text. The AI points are written from the made-up sample's own masked numbers, as a checked answer would be.
 */
internal object TAi {
    const val MODEL = "openai/gpt-oss-120b"
    private val now = Sample.now.toEpochMilli()
    private val today = Sample34.today
    val models = listOf(MODEL, "llama-3.3-70b-versatile", "openai/gpt-oss-20b", "qwen/qwen3.8-27b", "llama-3.1-8b-instant")
    val input = AiInput(Sample34.today, Sample34.zone, Sample34.days, Sample34.scores)
    private val week = AiQ.Preset(AiQuestions.WEEK)
    private val wk = AiMask.build(week, input).first
    private val preview = AiRun.preview(week, input, MODEL)

    private fun v(key: String, d: Int): Int = (wk.obj("metrics")!!.obj(key)!!.obj("by_day")!!.num("$d") ?: 0.0).toInt()
    private fun usual(key: String): Pair<Int, Int> = wk.obj("metrics")!!.obj(key)!!.arr("usual")!!.l.map { (it as J.Num).v.toInt() }.let { it[0] to it[1] }
    private fun wkMean(key: String, w: Int): Int = (wk.obj("metrics")!!.obj(key)!!.obj("by_week")!!.num("$w") ?: 0.0).toInt()
    private fun hm(min: Int) = "${min / 60} h ${min % 60} min"
    private fun dir(a: Int, b: Int, up: String, down: String) = if (a >= b) up else down
    private fun vs(v: Int, u: Pair<Int, Int>) = when { v < u.first -> "below"; v > u.second -> "above"; else -> "inside" }

    /** 5.2 row 16 (P-23): what the phone keeps: AiCheck.check writes the minutes of a passed answer with Fmt.dur. */
    private fun kept(a: AiAnswer) = a.copy(points = a.points.map { it.copy(text = AiCheck.durations(it.text)) })

    private val todayRead = kept(AiAnswer(AiQuestions.TODAY, AiQuestions.text(AiQuestions.TODAY), MODEL, listOf(
        AiPoint("Readiness is ${v("readiness", 0)} today, ${vs(v("readiness", 0), usual("readiness"))} your usual ${usual("readiness").first} to ${usual("readiness").second}.", listOf("readiness"), listOf(v("readiness", 0).toDouble())),
        AiPoint("You slept ${hm(v("sleep", 0))} (${v("sleep", 0)} min) last night, ${vs(v("sleep", 0), usual("sleep"))} your usual ${usual("sleep").first} to ${usual("sleep").second} min.", listOf("sleep"), listOf(v("sleep", 0).toDouble())),
        AiPoint("HRV was ${v("hrv", 0)} ms, ${abs(v("hrv", 0) - v("hrv", -1))} ms ${dir(v("hrv", 0), v("hrv", -1), "above", "below")} the night before.", listOf("hrv"), listOf(v("hrv", 0).toDouble(), v("hrv", -1).toDouble())),
    ), 1, now - 3 * 3_600_000L, now - 3 * 3_600_000L, today))

    private val weekRead = kept(AiAnswer(AiQuestions.WEEK, AiQuestions.text(AiQuestions.WEEK), MODEL, listOf(
        AiPoint("Steps averaged ${Fmt.count(wkMean("steps", 0))} a day this week, against ${Fmt.count(wkMean("steps", -1))} the week before.", listOf("steps"), listOf(wkMean("steps", 0).toDouble(), wkMean("steps", -1).toDouble())),
        AiPoint("Resting heart rate averaged ${wkMean("rest", 0)} bpm, ${dir(wkMean("rest", 0), wkMean("rest", -1), "up", "down")} from ${wkMean("rest", -1)} bpm.", listOf("rest"), listOf(wkMean("rest", 0).toDouble(), wkMean("rest", -1).toDouble())),
        AiPoint("Sleep averaged ${wkMean("sleep", 0)} min a night, ${vs(wkMean("sleep", 0), usual("sleep"))} your usual ${usual("sleep").first} to ${usual("sleep").second} min.", listOf("sleep"), listOf(wkMean("sleep", 0).toDouble())),
    ), 0, now - 40 * 60_000L, now - 40 * 60_000L, today))

    private val askRead = kept(AiAnswer("ask:mock", "Why was Tuesday a bad day?", MODEL, listOf(
        AiPoint("The data has no single cause. On Tuesday you slept ${v("sleep", -1)} min and your readiness was ${v("readiness", -1)}.", listOf("sleep", "readiness"), listOf(v("sleep", -1).toDouble(), v("readiness", -1).toDouble())),
        AiPoint("Stress minutes that day were ${v("stress", -1)}.", listOf("stress"), listOf(v("stress", -1).toDouble())),
    ), 2, now - 10 * 60_000L, now - 10 * 60_000L, today))

    private val explainRest = kept(AiAnswer("explain:rest", AiQ.Explain("rest").text, MODEL, listOf(
        AiPoint("Your resting heart rate was ${v("rest", 0)} bpm today, ${vs(v("rest", 0), usual("rest"))} your usual ${usual("rest").first} to ${usual("rest").second} bpm.", listOf("rest"), listOf(v("rest", 0).toDouble())),
        AiPoint("It is the band's own resting heart rate for each day, not a reading taken at one moment.", listOf("rest"), emptyList()),
    ), 0, now - 5 * 60_000L, now - 5 * 60_000L, today))

    val sent = listOf(
        AiSent(now - 10 * 60_000L, now - 10 * 60_000L, "Why was Tuesday a bad day?", preview.second),
        AiSent(now - 40 * 60_000L, now - 40 * 60_000L, AiQuestions.text(AiQuestions.WEEK), preview.second),
    )

    private val savedAi = AiUi(keyEnd = "Q7xk", on = true, daily = true, seenSent = true, model = MODEL, models = models,
        leftToday = 996, limitToday = 1_000, sent = sent, previewData = Json.write(preview.first, 2), previewBody = preview.second)

    val saved: UiState = CS.ui.copy(ai = savedAi)
    val first: UiState = CS.ui.copy(ai = AiUi(keyEnd = "Q7xk", model = MODEL, models = models, previewData = savedAi.previewData, previewBody = savedAi.previewBody))
    val refused: UiState = CS.ui.copy(ai = AiUi(keyEnd = "Q7xk", seenSent = true, keyError = AiError.Key.text))
    val todayUi: UiState = CS.ui.copy(ai = savedAi.copy(answers = mapOf(todayRead.qKey to todayRead, weekRead.qKey to weekRead)))
    val ask: UiState = CS.ui.copy(ai = savedAi.copy(
        answers = mapOf(askRead.qKey to askRead, weekRead.qKey to weekRead),
        busy = setOf(AiQuestions.RECOVERY), errors = mapOf(AiQuestions.SLEEP to AiError.Limit(840).text),
    ))
    val off: UiState = CS.ui
    val explain: UiState = CS.hist("rest").copy(ai = savedAi.copy(answers = mapOf(explainRest.qKey to explainRest)))
    val explainBefore: UiState = CS.hist("rest").copy(ai = savedAi)
}

class ClearAiShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val settings = listOf("settings", "settings-ai")

    @Test fun settingsHome() = paparazzi.both(TAi.saved, stack = listOf("settings"))
    @Test fun settingsEmpty() = paparazzi.both(TAi.off, stack = settings)
    @Test fun settingsSaved() = paparazzi.both(TAi.saved, stack = settings)
    @Test fun settingsRefused() = paparazzi.both(TAi.refused, stack = settings)
    @Test fun whatIsSentFirst() = paparazzi.both(TAi.first, stack = settings + "ai-sent")
    @Test fun whatIsSent() = paparazzi.both(TAi.saved, stack = settings + "ai-sent")
    @Test fun ask() = paparazzi.both(TAi.ask, stack = listOf("ai"))
    @Test fun askOff() = paparazzi.both(TAi.off, stack = listOf("ai"))
    @Test fun explainBefore() = paparazzi.both(TAi.explainBefore, stack = listOf("number:rest"))
    @Test fun explainAnswered() = paparazzi.both(TAi.explain, stack = listOf("number:rest"))
    @Test fun privacy() = paparazzi.both(stack = listOf("settings", "settings-privacy"))
}

class ClearAiLargeTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun settingsEmpty() = paparazzi.both(TAi.off, stack = listOf("settings", "settings-ai"))
    @Test fun settingsSaved() = paparazzi.both(TAi.saved, stack = listOf("settings", "settings-ai"))
    @Test fun settingsRefused() = paparazzi.both(TAi.refused, stack = listOf("settings", "settings-ai"))
    @Test fun whatIsSent() = paparazzi.both(TAi.saved, stack = listOf("settings", "settings-ai", "ai-sent"))
    @Test fun todayCard() = paparazzi.cardAlone(TAi.todayUi)
    @Test fun explainAnswered() = paparazzi.both(TAi.explain, stack = listOf("number:rest"))
}

/** Today is longer than the tall frame: these frames are 1080 x 7000 so the AI card shows in its place at the foot. */
class ClearAiTodayShotsTest {
    @get:Rule val paparazzi = app.cash.paparazzi.Paparazzi(deviceConfig = clearDevice(tall = true).copy(screenHeight = 7_000), useDeviceResolution = true)

    @Test fun todayCard() = paparazzi.both(TAi.todayUi, tab = 0)
    @Test fun todayWithAiOff() = paparazzi.both(TAi.off, tab = 0)
}

/** The AI card in a frame of its own (200 % text makes Today too long for one image). */
private fun app.cash.paparazzi.Paparazzi.cardAlone(st: UiState) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            androidx.compose.runtime.CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(air.bg)) {
                    DetailScreen("Today", null) { AiTodayCard(st) }
                }
            }
        }
    }
}
