package app.small.airlive

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.3 fork DEVICES: the TV page's server logic (H7), the hooks' detector (H18), the repeater's packet (H20), the two
 * hearts' numbers (H14) and the lights' plans and protocol lines (I6). Made-up addresses on private ranges and made-up
 * heart rates only.
 */
class OutNetTest {
    private val pin = "042517"
    private val token = "0123456789abcdef0123456789abcdef"
    private val snap = TvSnap(72, 2, "Easy", 58, null, IntArray(600) { if (it < 590) 0 else 70 + it % 3 }, 1_000L, true)

    private fun req(head: String) = TvHttp.parse(head)!!

    private fun route(r: TvReq, body: String = "", g: TvGuard = TvGuard(), from: String = "192.168.0.23", now: Long = 0) =
        TvHttp.route(r, body, pin, token, { snap }, g, from, now)

    // ---------------------------------------------------------------- H7

    @Test fun parsesRequestLineQueryAndCookies() {
        val r = req("GET /live.json?x=1&y=a%20b HTTP/1.1\r\nHost: 192.168.0.5:8787\r\nCookie: a=1; airlive=$token\r\nContent-Length: 12\r\n\r\n")
        assertEquals("GET", r.method)
        assertEquals("/live.json", r.path)
        assertEquals("a b", r.query["y"])
        assertEquals(token, r.cookies["airlive"])
        assertEquals(12, r.length)
        assertNull(TvHttp.parse("hello"))
        assertNull(TvHttp.parse("DELETE / HTTP/1.1\r\n\r\n"))
        assertNull(TvHttp.parse("GET relative HTTP/1.1\r\n\r\n"))
        assertEquals(TvHttp.MAX_BODY, req("POST /pin HTTP/1.1\r\nContent-Length: 99999\r\n\r\n").length)
    }

    @Test fun withoutTheCookieOnlyThePinForm() {
        val home = route(req("GET / HTTP/1.1\r\n\r\n"))
        assertEquals(200, home.status)
        assertTrue(home.text.contains("name=\"pin\""))
        assertFalse(home.text.contains("live.json"))
        val js = route(req("GET /live.json HTTP/1.1\r\n\r\n"))
        assertEquals(401, js.status)
        assertFalse(js.text.contains("72"))
        assertEquals(404, route(req("GET /secret HTTP/1.1\r\n\r\n")).status)
    }

    @Test fun rightPinGivesTheCookieAndThePage() {
        val bad = route(req("POST /pin HTTP/1.1\r\n\r\n"), "pin=000000")
        assertEquals(401, bad.status)
        val ok = route(req("POST /pin HTTP/1.1\r\n\r\n"), "pin=$pin")
        assertEquals(303, ok.status)
        assertTrue(ok.extra.any { it.startsWith("Set-Cookie: airlive=$token") && it.contains("HttpOnly") })
        val page = route(req("GET / HTTP/1.1\r\nCookie: airlive=$token\r\n\r\n"))
        assertTrue(page.text.contains("live.json"))
        val js = route(req("GET /live.json HTTP/1.1\r\nCookie: airlive=$token\r\n\r\n"))
        assertEquals(200, js.status)
        val o = Json.parse(js.text) as J.Obj
        assertEquals(72.0, o.num("bpm"))
        assertEquals("Easy", o.str("zoneWord"))
        assertEquals(600, o.arr("line")!!.l.size)
        // a wrong cookie of the same length is refused
        assertEquals(401, route(req("GET /live.json HTTP/1.1\r\nCookie: airlive=${token.reversed()}\r\n\r\n")).status)
    }

    @Test fun fiveWrongPinsLockThatAddressForAMinute() {
        val g = TvGuard()
        repeat(5) { route(req("POST /pin HTTP/1.1\r\n\r\n"), "pin=111111", g, now = it * 1000L) }
        assertEquals(429, route(req("POST /pin HTTP/1.1\r\n\r\n"), "pin=$pin", g, now = 6_000).status)
        // another address is not locked; the first is free again after a minute
        assertEquals(303, route(req("POST /pin HTTP/1.1\r\n\r\n"), "pin=$pin", g, from = "192.168.0.24", now = 6_000).status)
        assertEquals(303, route(req("POST /pin HTTP/1.1\r\n\r\n"), "pin=$pin", g, now = 70_000).status)
    }

    @Test fun pinCompareAndMaking() {
        assertTrue(TvHttp.same("123456", "123456"))
        assertFalse(TvHttp.same("123456", "123457"))
        assertFalse(TvHttp.same("12345", "123456"))
        assertFalse(TvHttp.same(null, "123456"))
        val r = java.util.Random(7)
        repeat(50) { assertTrue(TvHttp.pin(r).matches(Regex("[0-9]{6}"))) }
        assertTrue(TvHttp.token(r).matches(Regex("[0-9a-f]{32}")))
    }

    @Test fun wireFormat() {
        val w = String(TvHttp.write(TvResp(200, "text/plain", "abc".toByteArray())))
        assertTrue(w.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(w.contains("Content-Length: 3\r\n"))
        assertTrue(w.endsWith("\r\n\r\nabc"))
        val head = String(TvHttp.write(TvResp(200, "text/plain", "abc".toByteArray()), head = true))
        assertTrue(head.endsWith("\r\n\r\n"))
        assertTrue(head.contains("Content-Length: 3"))
    }

    @Test fun privateAddressesOnlyAndWifiFirst() {
        fun ip(vararg b: Int) = b.map { it.toByte() }.toByteArray()
        assertTrue(TvAddr.private(ip(10, 1, 2, 3)))
        assertTrue(TvAddr.private(ip(172, 16, 0, 9)))
        assertTrue(TvAddr.private(ip(172, 31, 255, 1)))
        assertTrue(TvAddr.private(ip(192, 168, 0, 23)))
        assertFalse(TvAddr.private(ip(172, 32, 0, 1)))
        assertFalse(TvAddr.private(ip(8, 8, 8, 8)))
        assertFalse(TvAddr.private(ip(100, 64, 0, 1)))
        val ifs = listOf(
            Iface("rmnet_data0", true, false, listOf(ip(10, 20, 30, 40))),
            Iface("lo", true, true, listOf(ip(127, 0, 0, 1))),
            Iface("wlan0", true, false, listOf(ip(192, 168, 0, 23))),
        )
        assertEquals("192.168.0.23", TvAddr.text(TvAddr.pick(ifs)!!))
        assertNull(TvAddr.pick(ifs.filter { it.name != "wlan0" }))
        assertNull(TvAddr.pick(listOf(Iface("wlan0", false, false, listOf(ip(192, 168, 0, 23))))))
    }

    @Test fun snapshotNeverShowsAStaleBpmAsNow() {
        val z = Zones(40, 60)
        val live = CS.ui.copy(connected = true, bpm = 120, hrStaleS = 1, age = 40, restTyped = 60, history = null, restLatest = null, realMax = null)
        val a = TvSnap.of(live, null, 5)
        assertEquals(120, a.bpm)
        assertEquals(z.zoneOf(120), a.zone)
        val stale = TvSnap.of(live.copy(hrStaleS = 30), null, 5)
        assertNull(stale.bpm)
        assertNull(stale.zone)
        assertTrue(stale.json().contains("\"bpm\":null"))
        assertNull(TvSnap.of(live.copy(connected = false), null, 5).bpm)
    }

    @Test fun pagesUseNothingFromTheInternet() {
        for (page in listOf(TvPage.live(), TvPage.pinForm("x"))) {
            // the SVG namespace is a name, not an address the page loads
            val p = page.replace("http://www.w3.org/2000/svg", "")
            assertFalse(p.contains("http://"))
            assertFalse(p.contains("https://"))
            assertFalse(p.contains("//fonts"))
        }
        assertEquals("&lt;b&gt;", TvPage.esc("<b>"))
    }

    @Test fun watchersCountTheLast10Seconds() {
        val w = TvWatchers()
        w.saw("192.168.0.2", 0); w.saw("192.168.0.3", 5_000); w.saw("192.168.0.2", 6_000)
        assertEquals(2, w.count(7_000))
        assertEquals(1, w.count(15_500))
        assertEquals(0, w.count(30_000))
    }

    // ---------------------------------------------------------------- H18

    @Test fun zoneChangedOnlyAfter20SecondsHeld() {
        val z = Zones(40, 60) // zone bounds 120, 132, 144, 156, 168
        val d = HookDetector()
        var ev = emptyList<HookEvent>()
        for (t in 0..30) ev = ev + d.feed(t * 1000L, 110, z, false, null) // below zones: set silently
        assertTrue(ev.isEmpty())
        // flapping into zone 1 for 10 s: nothing
        for (t in 31..40) ev = ev + d.feed(t * 1000L, 125, z, false, null)
        for (t in 41..45) ev = ev + d.feed(t * 1000L, 110, z, false, null)
        assertTrue(ev.isEmpty())
        // held 20 s: one event with the new zone
        for (t in 46..70) ev = ev + d.feed(t * 1000L, 125, z, false, null)
        assertEquals(1, ev.size)
        assertEquals(HookDetector.ZONE_CHANGED, ev[0].action)
        assertEquals(1, ev[0].zone)
        assertEquals(66_000L, ev[0].at)
    }

    @Test fun heartRateAboveOnceUntilFiveBelow() {
        val d = HookDetector()
        val seq = listOf(140, 151, 155, 149, 147, 152, 144, 151)
        val ev = seq.flatMapIndexed { i, b -> d.feed(i * 1000L, b, null, false, 150) }.filter { it.action == HookDetector.HR_ABOVE }
        assertEquals(listOf(151, 151), ev.map { it.bpm })
    }

    @Test fun sessionStartAndEnd() {
        val d = HookDetector()
        assertTrue(d.feed(0, null, null, false, null).isEmpty())
        assertEquals(HookDetector.SESSION_STARTED, d.feed(1, null, null, true, null).single().action)
        assertTrue(d.feed(2, null, null, true, null).isEmpty())
        assertEquals(HookDetector.SESSION_ENDED, d.feed(3, null, null, false, null).single().action)
        assertEquals("ZONE_CHANGED", HookDetector.short(HookDetector.ZONE_CHANGED))
    }

    // ---------------------------------------------------------------- H20

    @Test fun repeaterPacketReadsBackAsTheSameReading() {
        val p = HrPacket.encode(72, listOf(830, 845), true)
        val r = HeartRate.parse(p)!!
        assertEquals(72, r.bpm)
        assertEquals(true, r.contact)
        assertEquals(2, r.rrMs.size)
        assertTrue(kotlin.math.abs(r.rrMs[0] - 830) <= 1 && kotlin.math.abs(r.rrMs[1] - 845) <= 1)
        val plain = HrPacket.encode(64, emptyList(), null)
        assertArrayEquals(byteArrayOf(0, 64), plain)
        assertNull(HeartRate.parse(plain)!!.contact)
        val wide = HeartRate.parse(HrPacket.encode(300, emptyList(), false))!!
        assertEquals(300, wide.bpm)
        assertEquals(false, wide.contact)
        // nonsense gaps dropped, at most 9 kept so the packet fits 20 bytes
        val many = HrPacket.encode(70, List(15) { 800 } + listOf(50, 9000), null)
        assertTrue(many.size <= 20)
        assertEquals(9, HeartRate.parse(many)!!.rrMs.size)
    }

    // ---------------------------------------------------------------- H14

    @Test fun duelWordsAndLabel() {
        assertEquals("You are 12 lower than Strap", Duel.words(70, 82, "Strap"))
        assertEquals("You are 3 higher than Strap", Duel.words(85, 82, "Strap"))
        assertEquals("Level with Strap", Duel.words(80, 80, "Strap"))
        assertEquals("Waiting for Strap's heart rate", Duel.words(80, null, "Strap"))
        assertEquals("Gym", Duel.label("  Gym ", "Strap X"))
        assertEquals("Strap X", Duel.label(null, "Strap X"))
        assertEquals("Second heart", Duel.label("", null))
    }

    @Test fun lowestMinuteNeeds45Readings() {
        assertNull(Duel.lowestMinute(IntArray(600)))
        val l = IntArray(600) { 90 }
        for (i in 300 until 360) l[i] = 62
        assertEquals(62, Duel.lowestMinute(l))
        val sparse = IntArray(600) { if (it % 2 == 0) 50 else 0 }
        assertNull(Duel.lowestMinute(sparse))
        assertNull(Duel.zones(null, 62))
        assertEquals(62, Duel.zones(30, 62)!!.rest)
    }

    @Test fun lineKeepsTheLast600Seconds() {
        var l: IntArray? = null
        for (v in 1..605) l = line600(l, v)
        assertEquals(600, l!!.size)
        assertEquals(6, l.first())
        assertEquals(605, l.last())
        assertEquals(0, freshBpm(CS.ui.copy(connected = true, bpm = 80, hrStaleS = 9)))
        assertEquals(80, freshBpm(CS.ui.copy(connected = true, bpm = 80, hrStaleS = 2)))
    }

    // ---------------------------------------------------------------- I6

    @Test fun bulbAddressesAndList() {
        assertTrue(Lights.ipOk("192.168.1.20"))
        assertFalse(Lights.ipOk("8.8.8.8"))
        assertFalse(Lights.ipOk("192.168.1"))
        assertFalse(Lights.ipOk("192.168.1.300"))
        val l = listOf(Bulb(BulbKind.WIZ, "192.168.1.20", "Desk"), Bulb(BulbKind.GOVEE, "192.168.1.21", "Strip|x;y"))
        val back = Bulb.list(Bulb.line(l))
        assertEquals(2, back.size)
        assertEquals("Desk", back[0].name)
        assertEquals(BulbKind.GOVEE, back[1].kind)
        assertTrue(Bulb.list("NOPE|1.2.3.4|x;WIZ|8.8.8.8|y").isEmpty())
        val m = Lights.merge(l, listOf(Bulb(BulbKind.WIZ, "192.168.1.20", "WiZ bulb"), Bulb(BulbKind.YEELIGHT, "192.168.1.22", "Lamp")))
        assertEquals(3, m.size)
        assertEquals("WiZ bulb", m[0].name)
    }

    @Test fun zoneColoursComeFromTheAppsZones() {
        for (z in 1..5) {
            val t = Lights.zoneTarget(z)
            val rgb = t.rgb!!
            val ch = listOf((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
            assertEquals(255, ch.max())
            // the same hue as the token: channel ratios kept within rounding
            val tok = LightAir.z[z - 1].toArgb()
            val tc = listOf((tok shr 16) and 0xFF, (tok shr 8) and 0xFF, tok and 0xFF)
            val k = 255.0 / tc.max()
            ch.zip(tc).forEach { (a, b) -> assertTrue(kotlin.math.abs(a - b * k) <= 1.0) }
        }
        assertNull(Lights.zoneTarget(0).rgb)
        assertEquals(2700, Lights.zoneTarget(0).kelvin)
        assertEquals(1, Lights.nightTarget(56, 58).bright)
        assertEquals(1, Lights.nightTarget(58, 58).bright)
        assertEquals(31, Lights.nightTarget(68, 58).bright)
        assertEquals(60, Lights.nightTarget(120, 58).bright)
    }

    @Test fun protocolLinesAreValidJson() {
        val c = LightTarget(0xFF533C, null, 70)
        val w = Json.parse(Lights.wiz(c)) as J.Obj
        assertEquals("setPilot", w.str("method"))
        assertEquals(255.0, w.obj("params")!!.num("r"))
        assertEquals(70.0, w.obj("params")!!.num("dimming"))
        val wNight = Json.parse(Lights.wiz(LightTarget(null, 2200, 1))) as J.Obj
        assertEquals(10.0, wNight.obj("params")!!.num("dimming")) // WiZ's own floor
        assertEquals(2200.0, wNight.obj("params")!!.num("temp"))
        val y = Lights.yeelight(c)
        assertTrue(y.endsWith("\r\n"))
        val yo = Json.parse(y.trim()) as J.Obj
        assertEquals("set_scene", yo.str("method"))
        assertEquals(listOf("color", 0xFF533C.toDouble(), 70.0), yo.arr("params")!!.l.map { (it as? J.Str)?.v ?: (it as J.Num).v })
        val g = Lights.govee(c).map { Json.parse(it) as J.Obj }
        assertEquals(listOf("turn", "colorwc", "brightness"), g.map { it.obj("msg")!!.str("cmd") })
        assertEquals(83.0, g[1].obj("msg")!!.obj("data")!!.obj("color")!!.num("g"))
        assertEquals("colour #FF533C at 70 %", c.words())
        assertEquals("zone 3 colour at 70 %", Lights.zoneTarget(3).words())
        assertEquals("warm white at 70 %", Lights.zoneTarget(0).words())
        assertEquals("warm white at 1 %", LightTarget(null, 2200, 1).words())
    }

    @Test fun hookLabelsArePlainWords() {
        assertEquals("Zone changed", HookDetector.label(HookDetector.ZONE_CHANGED))
        assertEquals("Heart rate above your number", HookDetector.label("HR_ABOVE"))
        assertEquals("Recording ended", HookDetector.label(HookDetector.SESSION_ENDED))
        assertEquals(4, HookDetector.ACTIONS.map { HookDetector.label(it) }.distinct().size)
    }

    @Test fun discoveryAnswersParse() {
        assertEquals(BulbKind.WIZ, Lights.parseWiz("{\"method\":\"getPilot\",\"env\":\"pro\",\"result\":{\"state\":true}}", "192.168.1.30")!!.kind)
        assertNull(Lights.parseWiz("{\"method\":\"getPilot\"}", "192.168.1.30"))
        assertNull(Lights.parseWiz("{\"result\":{}}", "8.8.8.8"))
        val yee = Lights.parseYee("HTTP/1.1 200 OK\r\nCache-Control: max-age=3600\r\nLocation: yeelight://192.168.1.31:55443\r\nmodel: color\r\nname: \r\n")!!
        assertEquals("192.168.1.31", yee.ip)
        assertEquals("Yeelight color", yee.name)
        val gov = Lights.parseGovee("{\"msg\":{\"cmd\":\"scan\",\"data\":{\"ip\":\"192.168.1.32\",\"device\":\"x\",\"sku\":\"H6000\"}}}")!!
        assertEquals("Govee H6000", gov.name)
        assertNull(Lights.parseGovee("{\"msg\":{\"cmd\":\"devStatus\",\"data\":{}}}"))
        assertNull(Lights.parseGovee("not json"))
        assertTrue(Lights.YEE_SEARCH.startsWith("M-SEARCH * HTTP/1.1\r\n"))
    }

    @Test fun plannerSendsOnlyChangesAndNotTooOften() {
        val z = Zones(40, 60) // zone 1 from 120, zone 2 from 132
        val p = LightPlanner()
        assertNull(p.next(0, LightMode.ZONE, null, z, 60))
        assertNull(p.next(0, LightMode.ZONE, 125, null, 60)) // no zones: nothing
        assertEquals(Lights.zoneTarget(1), p.next(0, LightMode.ZONE, 125, z, 60)) // first: at once
        assertNull(p.next(1_000, LightMode.ZONE, 126, z, 60)) // same zone
        assertNull(p.next(3_000, LightMode.ZONE, 135, z, 60)) // zone 2 not held 10 s yet
        assertNull(p.next(9_000, LightMode.ZONE, 135, z, 60))
        assertEquals(Lights.zoneTarget(2), p.next(13_000, LightMode.ZONE, 135, z, 60))
        p.reset()
        assertEquals(1, p.next(20_000, LightMode.NIGHT, 58, z, 58)!!.bright)
        assertNull(p.next(30_000, LightMode.NIGHT, 58, z, 58)) // no change
        assertEquals(10, p.next(31_000, LightMode.NIGHT, 61, z, 58)!!.bright) // 9 points up
        assertNull(p.next(31_500, LightMode.NIGHT, 62, z, 58)) // 3 points, but under 2 s
        assertNull(p.next(34_000, LightMode.NIGHT, 61, z, 58)) // back to what was sent
        assertEquals(13, p.next(35_000, LightMode.NIGHT, 62, z, 58)!!.bright) // 3 points after 4 s
        val q = LightPlanner()
        assertNull(q.next(0, LightMode.NIGHT, 70, z, null)) // night needs a resting value
        assertNotNull(q.next(0, LightMode.NIGHT, 70, z, 58))
        assertNull(q.next(1_000, LightMode.NIGHT, 90, z, 58)) // big change, but under 2 s
        assertNotNull(q.next(2_500, LightMode.NIGHT, 90, z, 58))
    }
}
