package app.small.airlive

import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * 4.14 fork B renders, Z11 push to your own server: Settings > Outside the app's section (off, on, the zero-network build),
 * the "x414:push" screen's top, and its sections on their own frames: a fresh start, the secret shown once with the
 * preview before the first Send this, a send running, the result with a week of sends, an MQTT broker, a day with no
 * line, a plain address that is not on your own network. Made-up servers (home.example, a private 192.168 address),
 * secret, client id and totals only.
 */
internal object PushSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = NetSamples.today
    val y: LocalDate = today.minusDays(1)

    const val SECRET = "4f9c2b7e1a03d58c6e2f91b0a7d43c58e1f06b29d7a4c3e85b10f6a2d9c47e13"
    const val CLIENT = "airlive-3c9e01ab"

    val web = PushTarget(PushWay.WEB, url = "https://home.example/api/webhook/air-live-made-up")
    val plain = PushTarget(PushWay.WEB, url = "http://192.168.1.20:8123/api/webhook/air-live-made-up")
    val broker = PushTarget(PushWay.MQTT, host = "192.168.1.20", port = 1883, tls = false, topic = Push.TOPIC, user = "airlive")
    val bad = PushTarget(PushWay.WEB, url = "http://example.org/hook")

    val totals = PushTotals(y, steps = 8_123, distanceM = 6_012, caloriesKcal = 2_211, restingBpm = 61, hrvMs = 39, sleepMin = 412, activeZoneMin = 34, readiness = 72)
    private val part = PushTotals(y, steps = 8_123, distanceM = 6_012, caloriesKcal = 2_211, restingBpm = 61)

    fun preview(t: PushTarget, tot: PushTotals = totals, secret: Boolean = true): PushPreview {
        val body = Push.body(tot)
        val sig = if (secret) Push.sign(SECRET, body) else null
        val c = Push.check(t) as? TargetCheck.Ok
        return PushPreview(tot.day, body, sig, if (sig != null && c != null) Push.wire(t, c, body, sig, CLIENT) else null, Push.missing(tot))
    }

    private fun at(d: LocalDate, h: Int, m: Int) = NetSamples.at(d, h, m)

    val log: List<PushSend> = buildList {
        add(PushSend(at(today, 8, 14), y, true, "Your server took it (HTTP 200).", 233))
        add(PushSend(at(today.minusDays(1), 9, 2), today.minusDays(2), true, "Your server took it (HTTP 200).", 231))
        add(PushSend(at(today.minusDays(2), 9, 14), today.minusDays(3), true, "Your server took it (HTTP 204).", 229))
        add(PushSend(at(today.minusDays(2), 8, 44), today.minusDays(3), false, "Your server did not answer in 20 seconds.", 229))
        add(PushSend(at(today.minusDays(3), 8, 31), today.minusDays(4), true, "Your server took it (HTTP 200).", 232))
    }

    val fresh = PushUi(ready = true)
    val before = PushUi(ready = true, target = web, secretTail = SECRET.takeLast(4), secretOnce = SECRET, preview = preview(web))
    val running = before.copy(secretOnce = null, approvedFor = Push.print(web), busy = true)
    val result = PushUi(
        ready = true, target = web, secretTail = SECRET.takeLast(4), approvedFor = Push.print(web), sentDay = y,
        preview = preview(web), log = log, job = true,
    )
    val mqtt = PushUi(ready = true, target = broker, hasPass = true, secretTail = SECRET.takeLast(4), approvedFor = Push.print(broker), preview = preview(broker), job = false)
    val noDay = PushUi(ready = true, target = plain, secretTail = SECRET.takeLast(4), previewWhy = Push.noDay(y))
    val partDay = PushUi(ready = true, target = plain, secretTail = SECRET.takeLast(4), preview = preview(plain, part))
    val badTarget = PushUi(ready = true, target = bad)

    fun ui(p: PushUi, on: Boolean = true): UiState = NetSamples.ui(p = p, prefs = if (on) mapOf(Push.ON to "1") else emptyMap())
}

class ClearPushShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun online() { NetGate.testOn = null }

    private val outside = "Outside the app"
    private val screen = listOf("settings", "settings-outside", X414.ROUTE + "push")
    private val zone: ZoneId = ZoneId.systemDefault()

    // Settings > Outside the app, the section alone
    @Test fun sectionOff() = paparazzi.afterAlone(PushSamples.ui(PushSamples.fresh, on = false), outside) { PushSection(it) }
    @Test fun sectionOn() = paparazzi.afterAlone(PushSamples.ui(PushSamples.result), outside) { PushSection(it) }
    @Test fun sectionWaiting() = paparazzi.afterAlone(PushSamples.ui(PushSamples.before), outside) { PushSection(it) }

    // The screen's top
    @Test fun screenFresh() = paparazzi.both(PushSamples.ui(PushSamples.fresh, on = false), stack = screen)
    @Test fun screenResult() = paparazzi.both(PushSamples.ui(PushSamples.result), stack = screen)

    // The sections, each on its own frame
    @Test fun serverFresh() = paparazzi.afterAlone(PushSamples.ui(PushSamples.fresh), "Your own server") { PushServerSection(it.out.push) }
    @Test fun serverBad() = paparazzi.afterAlone(PushSamples.ui(PushSamples.badTarget), "Your own server") { PushServerSection(it.out.push) }
    @Test fun serverPlain() = paparazzi.afterAlone(PushSamples.ui(PushSamples.noDay), "Your own server") { PushServerSection(it.out.push) }
    @Test fun serverMqtt() = paparazzi.afterAlone(PushSamples.ui(PushSamples.mqtt), "Your own server") { PushServerSection(it.out.push) }

    @Test fun secretNone() = paparazzi.afterAlone(PushSamples.ui(PushSamples.fresh), "Your own server") { PushSecretSection(it.out.push) }
    @Test fun secretOnce() = paparazzi.afterAlone(PushSamples.ui(PushSamples.before), "Your own server") { PushSecretSection(it.out.push) }
    @Test fun secretKept() = paparazzi.afterAlone(PushSamples.ui(PushSamples.result), "Your own server") { PushSecretSection(it.out.push) }

    @Test fun previewBefore() = paparazzi.afterAlone(PushSamples.ui(PushSamples.before), "Your own server") { PushPayloadSection(it.out.push, PushSamples.today) }
    @Test fun previewRunning() = paparazzi.afterAlone(PushSamples.ui(PushSamples.running), "Your own server") { PushPayloadSection(it.out.push, PushSamples.today) }
    @Test fun previewMqtt() = paparazzi.afterAlone(PushSamples.ui(PushSamples.mqtt), "Your own server") { PushPayloadSection(it.out.push, PushSamples.today) }
    @Test fun previewNoDay() = paparazzi.afterAlone(PushSamples.ui(PushSamples.noDay), "Your own server") { PushPayloadSection(it.out.push, PushSamples.today) }
    @Test fun previewPartDay() = paparazzi.afterAlone(PushSamples.ui(PushSamples.partDay), "Your own server") { PushPayloadSection(it.out.push, PushSamples.today) }

    @Test fun sendsResult() = paparazzi.afterAlone(PushSamples.ui(PushSamples.result), "Your own server") { PushSendsSection(it.out.push, true, zone, PushSamples.today) }
    @Test fun sendsRefusedJob() = paparazzi.afterAlone(PushSamples.ui(PushSamples.mqtt), "Your own server") { PushSendsSection(it.out.push, true, zone, PushSamples.today) }

    // Z3: the zero-network build
    @Test fun sectionOffline() {
        NetGate.testOn = false
        paparazzi.afterAlone(PushSamples.ui(PushSamples.fresh, on = false), outside) { PushSection(it) }
    }

    @Test fun screenOffline() {
        NetGate.testOn = false
        paparazzi.both(PushSamples.ui(PushSamples.fresh, on = false), stack = screen)
    }
}
