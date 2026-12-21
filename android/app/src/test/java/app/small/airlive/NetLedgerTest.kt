package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** 4.14 fork B: Z4 the request ledger (gate, line format, redaction, store, grouping, search), Z3 the gate's off branch, Z5 hashing. */
class NetLedgerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC
    private fun at(d: Int, h: Int, m: Int, s: Int = 0): Long = LocalDateTime.of(2026, 3, d, h, m, s).toInstant(ZoneOffset.UTC).toEpochMilli()

    @After fun detach() {
        NetGate.attach(null)
        NetGate.testOn = null
    }

    // ------------------------------------------------------------ the gate (Z3 + Z4)

    @Test fun gateWritesALineAndLetsTheRequestGoWhenOnline() {
        val got = ArrayList<NetLine>()
        NetGate.attach { got += it }
        got.clear() // lines other tests noted before a ledger was attached
        assertTrue(NetGate.gate(true, "Weather", "https://api.example.org/v1/forecast?latitude=1.00&longitude=2.00", "GET", "", at(20, 9, 0)))
        assertEquals(1, got.size)
        val l = got[0]
        assertEquals("Weather", l.kind)
        assertEquals("GET", l.method)
        assertEquals("https", l.scheme)
        assertEquals("api.example.org", l.host)
        assertEquals("/v1/forecast", l.path)
        assertEquals("latitude=1.00&longitude=2.00", l.query)
        assertTrue(l.went)
    }

    @Test fun zeroNetworkBuildSaysNoAndKeepsTheLineAsHeldBack() {
        val got = ArrayList<NetLine>()
        NetGate.attach { got += it }
        got.clear()
        assertFalse(NetGate.gate(false, "Map tile", "https://tile.example.org/15/1/2.png", "GET", "", at(20, 9, 0)))
        assertEquals(1, got.size)
        assertFalse(got[0].went)
        // the build's own answer in the unit tests (debug) is online; the off branch through the test switch
        assertTrue(NetGate.on)
        NetGate.testOn = false
        assertFalse(NetGate.on)
        assertFalse(NetGate.note("Map tile", "https://tile.example.org/15/1/3.png"))
        assertFalse(got.last().went)
    }

    @Test fun linesNotedBeforeTheLedgerIsReadAreWrittenOnceItIs() {
        NetGate.attach { } // takes what other tests left waiting
        NetGate.attach(null)
        NetGate.gate(true, "Early kind", "https://early.example.org/a", "GET", "", at(20, 7, 0))
        val got = ArrayList<NetLine>()
        NetGate.attach { got += it }
        assertTrue(got.any { it.kind == "Early kind" && it.host == "early.example.org" })
    }

    @Test fun secretsNeverReachALine() {
        val got = ArrayList<NetLine>()
        NetGate.attach { got += it }
        got.clear()
        NetGate.gate(true, "Google sign-in", "https://oauth.example.org/token?token=SECRETVALUE1&hl=en", "POST",
            Ledger.body("application/x-www-form-urlencoded", "grant_type=refresh_token&refresh_token=SECRETVALUE2&client_secret=SECRETVALUE3&client_id=abc.apps".toByteArray()) +
                "; " + Ledger.TOKEN_HEADER, at(20, 9, 0))
        val text = Ledger.line(got.single())
        for (s in listOf("SECRETVALUE1", "SECRETVALUE2", "SECRETVALUE3")) assertFalse(s, text.contains(s))
        assertTrue(text.contains("refresh_token=(not shown)"))
        assertTrue(text.contains("client_id=abc.apps"))
        assertTrue(text.contains("grant_type=refresh_token"))
        assertTrue(text.contains("sign-in token sent in a header, not shown"))
    }

    // ------------------------------------------------------------ redaction

    @Test fun secretNamesAreFoundInEveryCase() {
        for (n in listOf("refresh_token", "pageToken", "client_secret", "code_verifier", "code", "key", "api_key", "apiKey", "password", "id_token", "X-Session"))
            assertTrue(n, Ledger.secret(n))
        for (n in listOf("max_tokens", "latitude", "longitude", "client_id", "grant_type", "current", "timezone", "model", "hourly", "us_aqi"))
            assertFalse(n, Ledger.secret(n))
    }

    @Test fun queryFormAndJsonHideOnlyTheSecretValues() {
        assertEquals("a=1&refresh_token=(not shown)&b=2", Ledger.query("a=1&refresh_token=abc&b=2"))
        assertEquals("", Ledger.query(""))
        assertEquals("flag&x=1", Ledger.query("flag&x=1"))
        assertEquals("form: grant_type=authorization_code&code=(not shown)&code_verifier=(not shown)",
            Ledger.body("application/x-www-form-urlencoded", "grant_type=authorization_code&code=abc&code_verifier=def".toByteArray()))
        val j = Ledger.body("application/json; charset=UTF-8", """{"model":"m1","api_key":"k9","messages":[{"role":"user","content":"hi","session":"s"}],"max_tokens":600}""".toByteArray())
        assertEquals("""JSON: {"model":"m1","api_key":"(not shown)","messages":[{"role":"user","content":"hi","session":"(not shown)"}],"max_tokens":600}""", j)
        assertEquals("1,024 bytes of application/zip", Ledger.body("application/zip", ByteArray(1024)))
        assertEquals("", Ledger.body("application/json", null))
        assertEquals("8 characters that are not JSON", Ledger.json("not json"))
    }

    @Test fun addressesSplitWithTheirUserInfoDropped() {
        val l = Ledger.of(1L, " Weather ", "https://user:pw@api.example.org:8443/v1/x?latitude=1.23&token=zz#frag", "get", "", true)
        assertEquals("Weather", l.kind)
        assertEquals("GET", l.method)
        assertEquals("api.example.org:8443", l.host)
        assertEquals("/v1/x", l.path)
        assertEquals("latitude=1.23&token=(not shown)", l.query)
        assertEquals("https://api.example.org:8443/v1/x?latitude=1.23&token=(not shown)", l.address)
        val n = Ledger.of(1L, "K", "https://host.example?x=1", "GET", "", true)
        assertEquals("host.example", n.host); assertEquals("", n.path); assertEquals("x=1", n.query)
        val m = Ledger.of(1L, "Push to your server", "mqtts://broker.example:8883/airlive/day", "PUBLISH", "", true)
        assertEquals("mqtts", m.scheme); assertEquals("broker.example:8883", m.host); assertEquals("/airlive/day", m.path)
    }

    // ------------------------------------------------------------ the line format

    @Test fun linesReadBackExactlyWithTabsNewlinesAndBackslashes() {
        val l = NetLine(at(20, 9, 1), "AI question", "POST", "https", "api.example.org", "/v1/chat", "a=1",
            "JSON: {\"t\":\"x\\ty\\nz\"}\tand a tab\nand a line \\ end", went = false)
        val text = Ledger.line(l)
        assertFalse(text.contains('\n'))
        assertEquals(9, text.split('\t').size)
        assertEquals(l, Ledger.parse(text))
        assertNull(Ledger.parse("12345\t1\tonly three"))
        assertNull(Ledger.parse("notatime\t1\tk\tGET\thttps\th\t/\t\t"))
    }

    // ------------------------------------------------------------ the store, grouping and search

    private fun line(t: Long, kind: String, path: String = "/x", went: Boolean = true, sent: String = "") =
        NetLine(t, kind, "GET", "https", "api.example.org", path, "", sent, went)

    @Test fun storeKeepsEveryRequestByDayAndGroupsThem() {
        val st = LedgerStore(tmp.newFolder("ledger"), zone)
        st.append(line(at(19, 23, 59), "Weather"))
        repeat(3) { st.append(line(at(20, 8, it), "Map tile", "/15/1/$it.png")) }
        st.append(line(at(20, 9, 0), "Map tile", went = false))
        st.append(line(at(20, 10, 0), "Weather"))
        assertEquals(listOf(LocalDate.of(2026, 3, 20), LocalDate.of(2026, 3, 19)), st.dates())
        val gs = st.groups()
        assertEquals(listOf("Map tile", "Weather", "Weather"), gs.map { it.kind })
        val tiles = gs[0]
        assertEquals(LocalDate.of(2026, 3, 20), tiles.date)
        assertEquals(4, tiles.count)
        assertEquals(1, tiles.held)
        assertEquals(at(20, 8, 0), tiles.first)
        assertEquals(at(20, 9, 0), tiles.last)
        assertEquals(LocalDate.of(2026, 3, 19), gs[2].date)
        // the screen's days: newest first, each with its kinds
        val days = Ledger.days(gs)
        assertEquals(2, days.size)
        assertEquals(2, days[0].second.size)
        // the same counts kept one line at a time (the part's live counts)
        val m = LinkedHashMap<Pair<LocalDate, String>, LedgerGroup>()
        for (d in st.dates()) for (l in st.read(d)) Ledger.add(m, l, zone)
        assertEquals(gs, Ledger.sorted(m.values))
    }

    @Test fun aTornLastLineIsSkipped() {
        val dir = tmp.newFolder("ledger")
        val st = LedgerStore(dir, zone)
        st.append(line(at(20, 8, 0), "Weather"))
        File(dir, "2026-03-20.tsv").appendText("1774000000000\t1\tWea")
        assertEquals(1, st.read(LocalDate.of(2026, 3, 20)).size)
        assertEquals(1, st.groups().single().count)
    }

    @Test fun aDayAndKindOpensNewestFirstWithTheRestCounted() {
        val st = LedgerStore(tmp.newFolder("ledger"), zone)
        val n = Ledger.SHOW + 25
        for (i in 0 until n) st.append(line(at(20, 0, 0) + i * 1000L, "Map tile", "/t/$i.png"))
        st.append(line(at(20, 12, 0), "Weather"))
        val o = st.lines(LocalDate.of(2026, 3, 20), "Map tile")
        assertEquals(Ledger.SHOW, o.lines.size)
        assertEquals(25, o.more)
        assertEquals("/t/${n - 1}.png", o.lines.first().path)
        assertTrue(o.lines.zipWithNext().all { (a, b) -> a.at >= b.at })
    }

    @Test fun searchMatchesAnyPartIgnoringCaseNewestFirst() {
        val st = LedgerStore(tmp.newFolder("ledger"), zone)
        st.append(line(at(19, 8, 0), "Weather", "/v1/forecast"))
        st.append(line(at(20, 8, 0), "Forecast", "/v1/forecast"))
        st.append(line(at(20, 9, 0), "Map tile", "/15/1/2.png"))
        st.append(line(at(20, 10, 0), "AI question", "/v1/chat", sent = "JSON: {\"q\":\"Sleep\"}"))
        val f = st.find("FORECAST")
        assertEquals(2, f.total)
        assertEquals(listOf("Forecast", "Weather"), f.lines.map { it.kind })
        assertEquals(1, st.find("sleep").total)
        assertEquals(4, st.find("api.example").total)
        assertEquals(0, st.find("nothing like it").total)
        // many matches: the newest FIND_MAX shown, all counted
        repeat(Ledger.FIND_MAX + 5) { st.append(line(at(21, 0, 0) + it * 1000L, "Map tile")) }
        val many = st.find("map tile")
        assertEquals(Ledger.FIND_MAX + 6, many.total)
        assertEquals(Ledger.FIND_MAX, many.lines.size)
    }

    @Test fun forgetEmptiesTheLedger() {
        val dir = tmp.newFolder("ledger")
        val st = LedgerStore(dir, zone)
        st.append(line(at(20, 8, 0), "Weather"))
        File(dir, "keep.txt").writeText("not the ledger's")
        st.forget()
        assertTrue(st.dates().isEmpty())
        assertTrue(File(dir, "keep.txt").exists())
    }

    // ------------------------------------------------------------ words

    @Test fun rowAndBuildWords() {
        val today = LocalDate.of(2026, 3, 20)
        assertEquals("Empty: nothing has gone online yet", Ledger.rowWords(LedgerUi(), today))
        val u = LedgerUi(groups = listOf(
            LedgerGroup(today, "Map tile", 1203, 2, 0, 0), LedgerGroup(today.minusDays(1), "Weather", 9, 0, 0, 0),
        ))
        assertEquals("1,212 requests kept · 1,203 today · 2 held back", Ledger.rowWords(u, today))
        assertEquals("1 request", Ledger.count(1))
        assertEquals("This build: can go online when you switch a feature on", Ledger.buildWords(true))
        assertEquals("This build has no Internet permission: Android's App info shows it", Ledger.buildWords(false))
        assertEquals("Not in the zero-network build: it has no Internet access.", NetGate.OFF_WORDS)
        assertFalse(LedgerText.PRIVACY.contains('!'))
        assertTrue(LedgerText.PRIVACY.contains("private storage"))
    }

    // ------------------------------------------------------------ Z5

    @Test fun sha256OfAStreamMatchesThePublishedVector() {
        // FIPS 180-2, appendix B.1: SHA-256("abc")
        val (h, n) = Ledger.sha256("abc".byteInputStream())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", h)
        assertEquals(3L, n)
        assertEquals("ba7816bf 8f01cfea 414140de 5dae2223 b00361a3 96177a9c b410ff61 f20015ad", Ledger.spaced(h))
        assertEquals("00ff10", Ledger.hex(byteArrayOf(0, -1, 16)))
    }
}
