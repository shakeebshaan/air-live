package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.concurrent.thread

/**
 * 4.14 fork B: Z11 push to your own server, on made-up totals: the payload bytes, HMAC-SHA256 against RFC 4231, MQTT 3.1.1
 * packets against the standard's own examples, the private-range rule, when a send is due, and the plain HTTP and MQTT
 * clients against fake servers on this machine's loopback (nothing outside it is ever contacted).
 */
class PushTest {
    @get:Rule val tmp = TemporaryFolder()

    private val day: LocalDate = LocalDate.of(2026, 12, 5)
    private val secret = "made-up-secret-0123456789abcdef"

    private fun rec(): DayRec = DayRec(
        date = day, steps = 8123, distM = 6012.4, kcal = 2210.6, rest = 61.4, hrv = 38.6,
        night = Sleep(Instant.parse("2026-12-04T22:40:00Z"), Instant.parse("2026-12-05T06:10:00Z"), 412),
    )

    private val full = Push.totals(day, rec(), 34, 72)

    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    // ------------------------------------------------------------ the payload

    @Test fun payloadBytesAreExactAndNameEachTotal() {
        assertEquals(
            "{\"app\":\"Air Live\",\"v\":1,\"day\":\"2026-12-05\",\"steps\":8123,\"distance_m\":6012,\"calories_kcal\":2211," +
                "\"resting_hr_bpm\":61,\"hrv_ms\":39,\"sleep_min\":412,\"active_zone_min\":34,\"readiness\":72}",
            Push.body(full),
        )
        assertTrue(Push.missing(full).isEmpty())
        // a total the day does not have is left out, never sent as 0
        val thin = Push.totals(day, DayRec(date = day, steps = 5000), null, null)
        assertEquals("{\"app\":\"Air Live\",\"v\":1,\"day\":\"2026-12-05\",\"steps\":5000}", Push.body(thin))
        assertEquals(7, Push.missing(thin).size)
        assertEquals(8, Push.FIELDS.size)
    }

    @Test fun payloadCarriesOnlyTheNamedTotals() {
        val o = Json.parse(Push.body(full)) as J.Obj
        assertEquals(setOf("app", "v", "day") + Push.FIELDS.map { it.first }, o.m.keys)
    }

    @Test fun totalsComeFromTheDayTable() {
        val other = DayRec(date = day.minusDays(1), steps = 1)
        val s = UiState(ins = Ins(day.plusDays(1), year = listOf(other, rec()), active = Active(10, 12, listOf(day to 34, day.minusDays(1) to 5))))
        val t = Push.totalsFrom(s, day)!!
        assertEquals(8123, t.steps)
        assertEquals(412, t.sleepMin)
        assertEquals(34, t.activeZoneMin)
        assertNull(Push.totalsFrom(s, day.minusDays(3)))
        assertNull(Push.totalsFrom(UiState(), day))
    }

    // ------------------------------------------------------------ signing

    @Test fun hmacMatchesRfc4231() {
        // RFC 4231 test case 1
        assertEquals("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            Push.hex(Push.hmac(ByteArray(20) { 0x0b }, "Hi There".toByteArray())))
        // RFC 4231 test case 2
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            Push.hex(Push.hmac("Jefe".toByteArray(), "what do ya want for nothing?".toByteArray())))
        // the app signs the body's bytes under the secret's text, as the receiver's check on screen does
        val body = Push.body(full)
        assertEquals(Push.hex(Push.hmac(secret.toByteArray(), body.toByteArray())), Push.sign(secret, body))
        assertEquals(64, Push.newSecret().length)
        assertTrue(Push.newClient().matches(Regex("airlive-[0-9a-f]{8}")))
    }

    // ------------------------------------------------------------ MQTT 3.1.1

    @Test fun remainingLengthMatchesTheStandardsTable() {
        // MQTT 3.1.1 section 2.2.3, table 2.4, and its worked example (321 = 0xC1 0x02)
        assertArrayEquals(bytes(0x00), Mqtt.len(0))
        assertArrayEquals(bytes(0x40), Mqtt.len(64))
        assertArrayEquals(bytes(0x7F), Mqtt.len(127))
        assertArrayEquals(bytes(0x80, 0x01), Mqtt.len(128))
        assertArrayEquals(bytes(0xC1, 0x02), Mqtt.len(321))
        assertArrayEquals(bytes(0xFF, 0x7F), Mqtt.len(16_383))
        assertArrayEquals(bytes(0x80, 0x80, 0x01), Mqtt.len(16_384))
        assertArrayEquals(bytes(0xFF, 0xFF, 0x7F), Mqtt.len(2_097_151))
        assertArrayEquals(bytes(0x80, 0x80, 0x80, 0x01), Mqtt.len(2_097_152))
        assertArrayEquals(bytes(0xFF, 0xFF, 0xFF, 0x7F), Mqtt.len(268_435_455))
    }

    @Test fun stringsMatchTheStandardsExample() {
        // section 1.5.3, figure 1.3: "A" then U+2A6D4
        assertArrayEquals(bytes(0x00, 0x05, 0x41, 0xF0, 0xAA, 0x9B, 0x94), Mqtt.str("A𪛔"))
    }

    @Test fun connectMatchesTheStandardsVariableHeader() {
        val p = Mqtt.connect("c", "u", "p", keepAlive = 10)
        // section 3.1.2.10, figure 3.6: protocol name, level 4, keep alive 10; its flags 0xCE carry a will (flag and QoS 1),
        // which Air Live never sends: 0xCE without those two bits
        val flags = 0xCE and 0x04.inv() and 0x08.inv()
        assertArrayEquals(bytes(
            0x10, 19,
            0x00, 0x04, 0x4D, 0x51, 0x54, 0x54, 0x04, flags, 0x00, 0x0A,
            0x00, 0x01, 0x63, 0x00, 0x01, 0x75, 0x00, 0x01, 0x70,
        ), p)
        assertEquals(0x02, Mqtt.connect("c", null, null)[9].toInt())
        assertEquals(0x82, Mqtt.connect("c", "u", null)[9].toInt() and 0xFF)
        // a password needs a user name (3.1.2.9): without one it is not sent
        assertArrayEquals(Mqtt.connect("c", null, null), Mqtt.connect("c", null, "p"))
    }

    @Test fun publishMatchesTheStandardsExample() {
        // section 3.3.2.3, figure 3.11: topic "a/b", packet identifier 10
        val p = Mqtt.publish("a/b", "hi".toByteArray(), 10)
        assertArrayEquals(bytes(0x33, 9, 0x00, 0x03, 0x61, 0x2F, 0x62, 0x00, 0x0A, 0x68, 0x69), p)
        // QoS 0, not retained: no packet identifier
        assertArrayEquals(bytes(0x30, 5, 0x00, 0x03, 0x61, 0x2F, 0x62), Mqtt.publish("a/b", ByteArray(0), 10, qos = 0, retain = false))
        assertArrayEquals(bytes(0xE0, 0x00), Mqtt.disconnect())
    }

    @Test fun answersAreRead() {
        assertEquals(0, Mqtt.connack(bytes(0x20, 0x02, 0x00, 0x00)))
        assertEquals(5, Mqtt.connack(bytes(0x20, 0x02, 0x01, 0x05)))
        assertNull(Mqtt.connack(bytes(0x40, 0x02, 0x00, 0x00)))
        assertTrue(Mqtt.puback(bytes(0x40, 0x02, 0x00, 0x01), 1))
        assertFalse(Mqtt.puback(bytes(0x40, 0x02, 0x00, 0x01), 2))
        assertTrue(Mqtt.refused(4).contains("user name or password"))
    }

    @Test fun mqttPayloadCarriesTheSignedTextAndItsSignature() {
        val body = Push.body(full)
        val sig = Push.sign(secret, body)
        val m = Json.parse(Mqtt.payload(body, sig)) as J.Obj
        assertEquals(body, m.str("body"))
        // the receiver's check, as written on the screen
        assertEquals("sha256=" + Push.sign(secret, m.str("body")!!), m.str("sig"))
    }

    // ------------------------------------------------------------ the server rule

    @Test fun plainOnlyToYourOwnNetwork() {
        for (h in listOf("192.168.0.1", "192.168.255.255", "10.0.0.5", "10.255.1.2", "172.16.0.1", "172.31.255.255", "homeassistant.local", "NAS.LOCAL."))
            assertTrue(h, Push.private(h))
        for (h in listOf("172.15.0.1", "172.32.0.1", "192.169.0.1", "8.8.8.8", "127.0.0.1", "example.com", "192.168.1.10.example.com",
            "010.0.0.1", "10.0.0", "10.0.0.256", ".local", "bad_name.local", ""))
            assertFalse(h, Push.private(h))
    }

    @Test fun webAddressesFollowTheRule() {
        assertEquals(TargetCheck.Ok(false, "home.example", 443, "/api/webhook/abc"), Push.web("https://home.example/api/webhook/abc"))
        assertEquals(TargetCheck.Ok(true, "192.168.1.20", 8123, "/api/webhook/abc"), Push.web(" http://192.168.1.20:8123/api/webhook/abc "))
        assertEquals(TargetCheck.Ok(true, "homeassistant.local", 8123, "/"), Push.web("http://homeassistant.local:8123"))
        assertEquals(TargetCheck.Ok(false, "home.example", 443, "/?x=1"), Push.web("https://home.example?x=1"))
        assertEquals(TargetCheck.Ok(false, "fd00::1", 8443, "/x"), Push.web("https://[fd00::1]:8443/x"))
        assertEquals(TargetCheck.Bad(Push.PLAIN_WEB), Push.web("http://example.org/hook"))
        for (u in listOf("", "home.example/x", "ftp://home.example/x", "https://user:pw@home.example/x", "https://home.example:99999/x",
            "https://home.example/a b", "https:///x", "https://home.example/x#part"))
            assertTrue(u, Push.web(u) is TargetCheck.Bad)
    }

    @Test fun brokersFollowTheRule() {
        val t = PushTarget(PushWay.MQTT, host = "broker.example")
        assertEquals(TargetCheck.Ok(false, "broker.example", 8883, Push.TOPIC), Push.check(t))
        assertEquals(TargetCheck.Bad(Push.PLAIN_MQTT), Push.check(t.copy(tls = false)))
        assertEquals(TargetCheck.Ok(true, "192.168.1.20", 1883, Push.TOPIC), Push.check(t.copy(host = "192.168.1.20", tls = false)))
        assertEquals(TargetCheck.Ok(false, "broker.example", 9000, "home/air"), Push.check(t.copy(port = 9000, topic = " home/air ")))
        for (bad in listOf(t.copy(port = 70_000), t.copy(topic = "air/#"), t.copy(topic = "air/+/x"), t.copy(topic = " "), t.copy(host = "mqtt://broker.example"),
            t.copy(host = "broker.example:1883"), t.copy(host = "")))
            assertTrue(bad.toString(), Push.check(bad) is TargetCheck.Bad)
    }

    @Test fun anotherServerAsksForApprovalAgain() {
        val web = PushTarget(url = "https://home.example/a")
        assertEquals(Push.print(web), Push.print(web.copy(host = "ignored for a web address")))
        assertFalse(Push.print(web) == Push.print(web.copy(url = "https://home.example/b")))
        val m = PushTarget(PushWay.MQTT, host = "192.168.1.20", user = "air")
        assertFalse(Push.print(m) == Push.print(m.copy(user = "other")))
        assertFalse(Push.print(m) == Push.print(m.copy(topic = "x/y")))
    }

    @Test fun theServerIsKeptAndReadBack() {
        val k = PushKeep.Mem()
        val t = PushTarget(PushWay.MQTT, host = "192.168.1.20", port = 1884, tls = false, topic = "home/air", user = "air")
        Push.save(k, t)
        assertEquals(t, Push.target(k))
        assertEquals(PushTarget(), Push.target(PushKeep.Mem()))
    }

    // ------------------------------------------------------------ when

    @Test fun dueOnceADayAfterEightAtMostFourTries() {
        val z = ZoneOffset.UTC
        fun t(h: Int, m: Int = 0): Long = LocalDateTime.of(2026, 12, 6, h, m).toInstant(z).toEpochMilli()
        assertNull(Push.due(t(7, 59), z, 0, null, null))
        assertEquals(day, Push.due(t(8), z, 0, null, null))
        assertNull(Push.due(t(9), z, 0, day, null))
        assertEquals(day, Push.due(t(9), z, 0, day.minusDays(1), null))
        assertNull(Push.due(t(9), z, 0, null, Tries(day, Push.MAX_TRIES, t(6))))
        assertNull(Push.due(t(9), z, 0, null, Tries(day, 1, t(8, 40))))
        assertEquals(day, Push.due(t(9), z, 0, null, Tries(day, 1, t(8, 29))))
        assertEquals(day, Push.due(t(9), z, 0, null, Tries(day.minusDays(1), Push.MAX_TRIES, t(6))))
        // a day that ends at 04:00: at 08:30 the last complete day is still the day before
        assertEquals(day, Push.due(t(8, 30), z, 240, null, null))
        assertEquals(day, Push.lastDay(t(8, 30), z, 240))
    }

    @Test fun triesCountUpForTheSameDay() {
        val a = Tries.after(null, day, 1000L)
        assertEquals(Tries(day, 1, 1000L), a)
        val b = Tries.after(a, day, 2000L)
        assertEquals(Tries(day, 2, 2000L), b)
        assertEquals(Tries(day.plusDays(1), 1, 3000L), Tries.after(b, day.plusDays(1), 3000L))
        assertEquals(b, Tries.parse(b.text()))
        assertNull(Tries.parse("nonsense"))
    }

    @Test fun theDailySendWaitsForTheFirstSendThis() {
        val k = PushKeep.Mem()
        PushPart.useKeep(k)
        val now = LocalDateTime.of(2026, 12, 6, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val end = DayClock.endMin
        try {
            DayClock.endMin = 0
            Out.cmd(OutCmd.Switch(Push.ON, true))
            val t = PushTarget(url = "https://home.example/api/webhook/made-up")
            Push.save(k, t)
            k.put(Push.K_SECRET, secret)
            assertNull("not approved yet", PushPart.dueDay(now))
            k.put(Push.K_APPROVED, Push.print(t))
            assertEquals(day, PushPart.dueDay(now))
            Push.save(k, t.copy(url = "https://other.example/hook"))
            assertNull("another server asks again", PushPart.dueDay(now))
            Push.save(k, t)
            Out.cmd(OutCmd.Switch(Push.ON, false))
            assertNull("switched off", PushPart.dueDay(now))
        } finally {
            Out.cmd(OutCmd.Switch(Push.ON, false))
            DayClock.endMin = end
            PushPart.useKeep(PushKeep.Mem())
        }
    }

    // ------------------------------------------------------------ the wire

    @Test fun plainHttpRequestIsExact() {
        val body = "{\"a\":1}"
        val req = String(Http1.request("192.168.1.20:8123", "/api/webhook/x", Push.headers("ab12"), body.toByteArray()))
        assertEquals(
            "POST /api/webhook/x HTTP/1.1\r\nHost: 192.168.1.20:8123\r\nContent-Type: application/json; charset=utf-8\r\n" +
                "User-Agent: AirLive\r\nX-Air-Live-Signature: sha256=ab12\r\nContent-Length: 7\r\nConnection: close\r\n\r\n{\"a\":1}",
            req,
        )
        assertEquals(204, Http1.status("HTTP/1.1 204 No Content"))
        assertEquals(500, Http1.status("HTTP/1.0 500 Server Error"))
        assertNull(Http1.status("SSH-2.0-x"))
        assertNull(Http1.status(null))
        assertEquals("192.168.1.20:8123", Push.hostHeader(TargetCheck.Ok(true, "192.168.1.20", 8123, "/"), 80))
        assertEquals("192.168.1.20", Push.hostHeader(TargetCheck.Ok(true, "192.168.1.20", 80, "/"), 80))
    }

    @Test fun previewShowsTheExactBytesAndNeverThePassword() {
        val body = Push.body(full)
        val sig = Push.sign(secret, body)
        val web = PushTarget(url = "http://192.168.1.20:8123/api/webhook/x")
        val wc = Push.check(web) as TargetCheck.Ok
        assertEquals(String(Http1.request("192.168.1.20:8123", "/api/webhook/x", Push.headers(sig), body.toByteArray())).replace("\r\n", "\n"),
            Push.wire(web, wc, body, sig, "airlive-test"))
        val m = PushTarget(PushWay.MQTT, host = "192.168.1.20", tls = false, user = "air")
        val mc = Push.check(m) as TargetCheck.Ok
        assertEquals(
            "CONNECT client id airlive-test, user name air, password (not shown), keep alive 30 s\n" +
                "PUBLISH topic airlive/day, QoS 1, kept by the broker (retain)\n" + Mqtt.payload(body, sig) + "\nDISCONNECT",
            Push.wire(m, mc, body, sig, "airlive-test"),
        )
        assertTrue(Push.sentWords(m, body, sig, "airlive-test").contains("password (not shown)"))
        assertTrue(Push.sentWords(web, body, sig, "").startsWith("JSON: $body; header X-Air-Live-Signature: sha256=$sig"))
        assertEquals("mqtt://192.168.1.20:1883/airlive/day", Push.mqttUrl(m, mc))
    }

    @Test fun plainHttpIsRefusedWhenTheNameIsNotOnYourNetwork() {
        // loopback is not your home network: the default rule refuses before connecting
        val t = PushTarget(url = "http://127.0.0.1:9/x")
        val r = PushNet.send(t, TargetCheck.Ok(true, "127.0.0.1", 9, "/x"), "{}", "00", null, "airlive-test", 2000)
        assertFalse(r.ok)
        assertTrue(r.words, r.words.contains("not on your own network"))
    }

    private fun loopback(): ServerSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))

    @Test fun plainHttpGoesOverItsOwnSocket() {
        val server = loopback()
        var got = ""
        val th = thread {
            server.accept().use { so ->
                so.soTimeout = 5000
                val inp = DataInputStream(so.getInputStream())
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) head.append(inp.readUnsignedByte().toChar())
                val len = Regex("Content-Length: (\\d+)").find(head)!!.groupValues[1].toInt()
                val b = ByteArray(len).also { inp.readFully(it) }
                got = head.toString() + String(b, Charsets.UTF_8)
                so.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                so.getOutputStream().flush()
            }
        }
        val port = server.localPort
        val body = Push.body(full)
        val sig = Push.sign(secret, body)
        val t = PushTarget(url = "http://127.0.0.1:$port/api/webhook/test")
        val r = PushNet.send(t, TargetCheck.Ok(true, "127.0.0.1", port, "/api/webhook/test"), body, sig, null, "airlive-test", 5000) { true }
        th.join(5000)
        server.close()
        assertTrue(r.words, r.ok)
        assertEquals("Your server answered 204", r.words)
        assertEquals(String(Http1.request("127.0.0.1:$port", "/api/webhook/test", Push.headers(sig), body.toByteArray())), got)
    }

    /** One MQTT packet as it arrived: the fixed header, the remaining length bytes and the rest. */
    private fun packet(inp: DataInputStream): ByteArray {
        val h = inp.readUnsignedByte()
        val lb = ArrayList<Int>()
        var len = 0
        var mult = 1
        while (true) {
            val b = inp.readUnsignedByte()
            lb += b
            len += (b and 127) * mult
            mult *= 128
            if ((b and 128) == 0) break
        }
        val rest = ByteArray(len).also { inp.readFully(it) }
        return byteArrayOf(h.toByte()) + ByteArray(lb.size) { lb[it].toByte() } + rest
    }

    @Test fun mqttConnectsPublishesAndDisconnects() {
        val server = loopback()
        val packets = ArrayList<ByteArray>()
        val th = thread {
            server.accept().use { so ->
                so.soTimeout = 5000
                val inp = DataInputStream(so.getInputStream())
                val out = so.getOutputStream()
                packets += packet(inp); out.write(bytes(0x20, 0x02, 0x00, 0x00)); out.flush()
                packets += packet(inp); out.write(bytes(0x40, 0x02, 0x00, 0x01)); out.flush()
                packets += packet(inp)
            }
        }
        val port = server.localPort
        val body = Push.body(full)
        val sig = Push.sign(secret, body)
        val t = PushTarget(PushWay.MQTT, host = "127.0.0.1", port = port, tls = false, user = "air")
        val r = PushNet.send(t, TargetCheck.Ok(true, "127.0.0.1", port, Push.TOPIC), body, sig, "made-up-pass", "airlive-test", 5000) { true }
        th.join(5000)
        server.close()
        assertTrue(r.words, r.ok)
        assertEquals(3, packets.size)
        assertArrayEquals(Mqtt.connect("airlive-test", "air", "made-up-pass"), packets[0])
        assertArrayEquals(Mqtt.publish(Push.TOPIC, Mqtt.payload(body, sig).toByteArray(), 1), packets[1])
        assertArrayEquals(Mqtt.disconnect(), packets[2])
    }

    @Test fun aRefusingBrokerIsSaidInWords() {
        val server = loopback()
        val th = thread {
            server.accept().use { so ->
                so.soTimeout = 5000
                packet(DataInputStream(so.getInputStream()))
                so.getOutputStream().write(bytes(0x20, 0x02, 0x00, 0x04))
                so.getOutputStream().flush()
            }
        }
        val port = server.localPort
        val t = PushTarget(PushWay.MQTT, host = "127.0.0.1", port = port, tls = false, user = "air")
        val r = PushNet.send(t, TargetCheck.Ok(true, "127.0.0.1", port, Push.TOPIC), "{}", "00", "wrong", "airlive-test", 5000) { true }
        th.join(5000)
        server.close()
        assertFalse(r.ok)
        assertTrue(r.words, r.words.contains("user name or password"))
    }

    // ------------------------------------------------------------ the list of sends

    @Test fun sendsAreKeptNewestFirst() {
        val dir = tmp.newFolder("push")
        val list = (1..(PushLog.KEEP + 5)).map { PushSend(it * 1000L, day, it % 2 == 0, "Your server\tanswered\n200", 180) }
        PushLog.write(dir, list.sortedByDescending { it.at })
        val back = PushLog.read(dir)
        assertEquals(PushLog.KEEP, back.size)
        assertEquals((PushLog.KEEP + 5) * 1000L, back.first().at)
        assertEquals("Your server answered 200", back.first().words)
        assertFalse(PushText.PRIVACY.contains('!'))
        assertTrue(PushText.PRIVACY.contains("private"))
    }
}
