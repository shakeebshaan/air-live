package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 4.4 I1 / I4: the Google account's logic: PKCE, the sign-in address and redirect, the tokens, the Google Health API's
 * requests and answers, the Drive backup's body, list and pruning, and the whole core against a fake Google on this
 * machine. Made-up client, tokens and readings only.
 */
class CloudTest {
    @get:Rule val tmp = TemporaryFolder()

    private val id = "1234567890-testclient.apps.googleusercontent.com"
    private val secret = "test-secret-0000"
    private val allScopes = CloudSetup.SCOPES.joinToString(" ")
    private val today = LocalDate.of(2026, 12, 6)
    private val t0 = 1_765_000_000_000L

    private fun form(body: String): Map<String, String> =
        body.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun day(d: Int) = """{"date":{"year":2026,"month":12,"day":$d}}"""
    private val azm = """{"rollupDataPoints":[
        {"civilStartTime":${day(5)},"civilEndTime":${day(6)},"activeZoneMinutes":{"sumInFatBurnHeartZone":"12","sumInCardioHeartZone":"16","sumInPeakHeartZone":"6"}},
        {"civilStartTime":${day(6)},"activeZoneMinutes":{"sumInFatBurnHeartZone":"4"}}]}"""
    private val zones = """{"rollupDataPoints":[{"civilStartTime":${day(5)},"timeInHeartRateZone":{"timeInHeartRateZones":[
        {"heartRateZone":"LIGHT","duration":"3600s"},{"heartRateZone":"MODERATE","duration":"1200.4s"},{"heartRateZone":"PEAK","duration":"60s"},
        {"heartRateZone":"HEART_RATE_ZONE_TYPE_UNSPECIFIED","duration":"5s"}]}}]}"""
    private val active = """{"rollupDataPoints":[{"civilStartTime":${day(5)},"activeMinutes":{"activeMinutesRollupByActivityLevel":[
        {"activityLevel":"LIGHT","activeMinutesSum":"95"},{"activityLevel":"VIGOROUS","activeMinutesSum":"22"}]}}]}"""
    private val sedentary = """{"rollupDataPoints":[{"civilStartTime":${day(5)},"sedentaryPeriod":{"durationSum":"30600s"}},{"civilStartTime":${day(6)},"sedentaryPeriod":{"durationSum":"27000s"}}]}"""
    private val profile = """{"name":"users/me/profile","autoWalkingStrideLengthMm":712,"userConfiguredWalkingStrideLengthMm":0,"autoRunningStrideLengthMm":"1104"}"""
    private fun tokenJson(access: String = "fake-access-1", refresh: String? = "fake-refresh-1", scope: String? = allScopes) =
        "{\"access_token\":\"$access\",\"expires_in\":3599" + (refresh?.let { ",\"refresh_token\":\"$it\"" } ?: "") + (scope?.let { ",\"scope\":\"$it\"" } ?: "") + ",\"token_type\":\"Bearer\"}"

    // ---------------------------------------------------------------- PKCE, the sign-in address, the redirect

    @Test fun pkceMatchesRfc7636Example() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun verifierIs64UnreservedCharacters() {
        val v = Pkce.verifier(SecureRandom())
        assertEquals(64, v.length)
        assertTrue(v.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertTrue(Pkce.state().length >= 20)
    }

    @Test fun authUrlCarriesEverythingGoogleNeeds() {
        val url = OAuth.authUrl(id, "challenge-x", "state-y")
        assertTrue(url.startsWith(CloudSetup.AUTH + "?"))
        val q = form(url.substringAfter('?'))
        assertEquals(id, q["client_id"])
        assertEquals("http://127.0.0.1:47615/", q["redirect_uri"])
        assertEquals("code", q["response_type"])
        assertEquals(allScopes, q["scope"])
        assertEquals("challenge-x", q["code_challenge"])
        assertEquals("S256", q["code_challenge_method"])
        assertEquals("state-y", q["state"])
        assertEquals("offline", q["access_type"])
        assertEquals("consent", q["prompt"])
    }

    @Test fun scopesAreTheThreeReadOnlyOnes() {
        assertEquals(3, CloudSetup.SCOPES.size)
        assertTrue(CloudSetup.SCOPES.none { it.contains("writeonly") })
        assertTrue(CloudSetup.SCOPES.all { it.startsWith("https://www.googleapis.com/auth/") })
    }

    @Test fun redirectParsing() {
        val r = OAuth.parseRedirect("GET /?state=abc&code=4%2F0Axyz&scope=a+b HTTP/1.1")!!
        assertEquals("4/0Axyz", r.code)
        assertEquals("abc", r.state)
        assertNull(r.error)
        val d = OAuth.parseRedirect("GET /?error=access_denied&state=abc HTTP/1.1")!!
        assertEquals("access_denied", d.error)
        assertNull(d.code)
        assertNull(OAuth.parseRedirect("GET /favicon.ico HTTP/1.1"))
        assertNull(OAuth.parseRedirect("GET /other?code=1&state=abc HTTP/1.1"))
        assertNull(OAuth.parseRedirect("POST /?code=1&state=abc HTTP/1.1"))
        assertNull(OAuth.parseRedirect("GET / HTTP/1.1"))
        assertNull(OAuth.parseRedirect(""))
        assertFalse(r.toString().contains("0Axyz"))
    }

    @Test fun tokenBodies() {
        val c = CloudClient(id, secret)
        val code = form(OAuth.codeBody(c, "the code", "ver"))
        assertEquals("authorization_code", code["grant_type"])
        assertEquals("the code", code["code"])
        assertEquals("ver", code["code_verifier"])
        assertEquals(secret, code["client_secret"])
        assertEquals(CloudSetup.REDIRECT, code["redirect_uri"])
        val ref = form(OAuth.refreshBody(c, "r1"))
        assertEquals("refresh_token", ref["grant_type"])
        assertEquals("r1", ref["refresh_token"])
        assertEquals("t", form(OAuth.revokeBody("t"))["token"])
    }

    @Test fun clientRules() {
        assertTrue(CloudRules.validId(id))
        assertFalse(CloudRules.validId("testclient.apps.googleusercontent.com"))
        assertFalse(CloudRules.validId("1234567890-test client.apps.googleusercontent.com"))
        assertFalse(CloudRules.validId("1234567890-abc.example.com"))
        assertTrue(CloudRules.validSecret(secret))
        assertFalse(CloudRules.validSecret("short"))
        assertFalse(CloudRules.validSecret("has a space in it"))
        assertEquals("ient", CloudRules.idEnd(id))
        val c = CloudClient(id, secret)
        assertFalse(c.toString().contains(secret))
        assertEquals(id, CloudClient.fromJson(c.toJson())!!.id)
        assertNull(CloudClient.fromJson("{\"id\":\"\"}"))
    }

    // ---------------------------------------------------------------- tokens

    @Test fun tokensFromSignInAndRefresh() {
        val t = CloudTokens.parse(tokenJson(), t0)!!
        assertEquals("fake-access-1", t.access)
        assertEquals(t0 + 3_599_000, t.expiresAt)
        assertEquals("fake-refresh-1", t.refresh)
        assertEquals(t0, t.signedAt)
        assertEquals(t0 + 7 * 86_400_000L, t.endsAt)
        assertTrue(t.has(CloudSetup.SCOPE_DRIVE))
        // a refresh answer has no refresh token and no scope: both stay, and so does the sign-in time
        val later = t0 + 3_600_000
        val r = CloudTokens.parse(tokenJson("fake-access-2", null, null), later, t)!!
        assertEquals("fake-access-2", r.access)
        assertEquals("fake-refresh-1", r.refresh)
        assertEquals(t.scope, r.scope)
        assertEquals(t0, r.signedAt)
        assertNull(CloudTokens.parse("{\"error\":\"invalid_grant\"}", t0))
        assertNull(CloudTokens.parse("not json", t0))
        assertFalse(t.toString().contains("fake"))
        val back = CloudTokens.fromJson(t.toJson())!!
        assertEquals(t.access, back.access); assertEquals(t.refresh, back.refresh); assertEquals(t.expiresAt, back.expiresAt); assertEquals(t.signedAt, back.signedAt)
    }

    @Test fun partialConsentShowsWhatIsMissing() {
        val t = CloudTokens.parse(tokenJson(scope = CloudSetup.SCOPE_HEALTH), t0)!!
        val u = CloudUi.of(CloudClient(id, secret), t, null)
        assertTrue(u.signedIn); assertTrue(u.health); assertFalse(u.profile); assertFalse(u.drive)
        assertEquals("ient", u.clientEnd)
        assertEquals(t0 + 7 * 86_400_000L, u.endsAt)
        val none = CloudUi.of(null, null, null)
        assertNull(none.clientEnd); assertFalse(none.signedIn); assertNull(none.readings)
    }

    // ---------------------------------------------------------------- Google Health API

    @Test fun rollUpBodyIsCivilDaysFromTheBandOnly() {
        val o = Json.parse(HealthApi.rollUpBody(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 7))) as J.Obj
        val start = o.obj("range")!!.obj("start")!!.obj("date")!!
        val end = o.obj("range")!!.obj("end")!!.obj("date")!!
        assertEquals(2026.0, start.num("year")); assertEquals(11.0, start.num("month")); assertEquals(30.0, start.num("day"))
        assertEquals(12.0, end.num("month")); assertEquals(7.0, end.num("day"))
        assertEquals(1.0, o.num("windowSizeDays"))
        assertEquals("users/me/dataSourceFamilies/google-wearables", o.str("dataSourceFamily"))
        assertEquals("https://h/v4/users/me/dataTypes/active-zone-minutes/dataPoints:dailyRollUp", HealthApi.rollUpUrl("https://h/v4", HealthApi.AZM))
    }

    @Test fun valuesAsGoogleSendsThem() {
        assertEquals(12L, HealthApi.long(J.Str("12")))
        assertEquals(12L, HealthApi.long(J.Num(12.0)))
        assertNull(HealthApi.long(J.Str("x")))
        assertEquals(3600L, HealthApi.seconds(J.Str("3600s")))
        assertEquals(13L, HealthApi.seconds(J.Str("12.5s")))
        assertEquals(0L, HealthApi.seconds(J.Str("0s")))
        assertNull(HealthApi.seconds(null))
    }

    @Test fun parsesEachRollUp() {
        val m = sortedMapOf<LocalDate, CloudDay>()
        HealthApi.parseRollUp(HealthApi.AZM, azm, m)
        HealthApi.parseRollUp(HealthApi.ZONES, zones, m)
        HealthApi.parseRollUp(HealthApi.ACTIVE, active, m)
        HealthApi.parseRollUp(HealthApi.SEDENTARY, sedentary, m)
        val d5 = m[LocalDate.of(2026, 12, 5)]!!
        assertEquals(34L, d5.azm)
        assertEquals(12L, d5.azmFatBurn); assertEquals(16L, d5.azmCardio); assertEquals(6L, d5.azmPeak)
        assertEquals(mapOf("LIGHT" to 3600L, "MODERATE" to 1200L, "PEAK" to 60L), d5.zoneS) // the unspecified zone is left out
        assertEquals(mapOf("LIGHT" to 95L, "VIGOROUS" to 22L), d5.activeMin)
        assertEquals(30_600L, d5.sedentaryS)
        val d6 = m[LocalDate.of(2026, 12, 6)]!!
        assertEquals(4L, d6.azm)
        assertNull(d6.azmCardio)
        assertTrue(d6.zoneS.isEmpty())
        assertTrue(CloudDay(today).empty)
    }

    @Test(expected = Json.Bad::class) fun notJsonThrows() {
        HealthApi.parseRollUp(HealthApi.AZM, "<html>", HashMap())
    }

    @Test fun emptyAnswerGivesNoDays() {
        val m = HashMap<LocalDate, CloudDay>()
        HealthApi.parseRollUp(HealthApi.AZM, "{}", m)
        assertTrue(m.isEmpty())
    }

    @Test fun strideSetByTheUserWinsElseAuto() {
        val s = HealthApi.parseProfile(profile)
        assertEquals(712L, s.walkMm) // the set value is 0 = not set
        assertFalse(s.walkSet)
        assertEquals(1104L, s.runMm)
        val set = HealthApi.parseProfile("""{"autoWalkingStrideLengthMm":712,"userConfiguredWalkingStrideLengthMm":745}""")
        assertEquals(745L, set.walkMm)
        assertTrue(set.walkSet)
        assertNull(HealthApi.parseProfile("{}").walkMm)
    }

    @Test fun readingsCacheRoundTrip() {
        val m = sortedMapOf<LocalDate, CloudDay>()
        HealthApi.parseRollUp(HealthApi.AZM, azm, m)
        HealthApi.parseRollUp(HealthApi.ZONES, zones, m)
        val r = CloudReadings(t0, m.values.toList(), CloudStride(712, null, 1104, null), listOf("sedentary time: refused"))
        val back = HealthApi.fromJson(HealthApi.toJson(r))!!
        assertEquals(r, back)
        assertEquals(34L + 4L, back.total { it.azm })
        assertEquals(3600L, back.zoneTotal("LIGHT"))
        assertNull(back.zoneTotal("VIGOROUS"))
        assertNull(HealthApi.fromJson("{"))
    }

    // ---------------------------------------------------------------- Drive

    @Test fun backupNameSortsByTime() {
        assertEquals("air-live-backup-2026-12-09-0310.zip", DriveApi.name(Instant.parse("2026-12-09T03:10:00Z"), ZoneOffset.UTC))
    }

    @Test fun multipartBody() {
        val b = "airlivetest"
        val meta = DriveApi.meta("air-live-backup-2026-12-09-0310.zip")
        val o = Json.parse(meta) as J.Obj
        assertEquals("appDataFolder", (o.arr("parents")!!.l[0] as J.Str).v)
        val body = String(DriveApi.head(b, meta)) + "ZIP" + String(DriveApi.tail(b))
        assertEquals("--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$b\r\nContent-Type: application/zip\r\n\r\nZIP\r\n--$b--\r\n", body)
        assertEquals("multipart/related; boundary=$b", DriveApi.contentType(b))
        assertTrue(DriveApi.boundary().matches(Regex("airlive[0-9a-f]{24}")))
        assertTrue(DriveApi.listUrl("https://d").contains("spaces=appDataFolder"))
        assertTrue(DriveApi.uploadUrl("https://u").contains("uploadType=multipart"))
    }

    private fun file(i: Int, name: String = "air-live-backup-2026-12-0$i-0300.zip") =
        """{"id":"f$i","name":"$name","size":"${1000 * i}","createdTime":"2026-12-0${i}T03:00:00.000Z"}"""

    @Test fun listAndPrune() {
        val body = "{\"files\":[" + (1..9).joinToString(",") { file(it) } + "," + file(5, "notes.txt") + "]}"
        val all = DriveApi.parseList(body)
        assertEquals(10, all.size)
        assertEquals("f9", all.first().id) // newest first
        assertEquals(9000L, all.first().size)
        assertEquals(Instant.parse("2026-12-09T03:00:00Z").toEpochMilli(), all.first().created)
        val gone = DriveApi.toDelete(all)
        assertEquals(listOf("f2", "f1"), gone.map { it.id }) // keeps the newest 7 backups; another file is never touched
        assertTrue(DriveApi.toDelete(all.take(5)).isEmpty())
    }

    // ---------------------------------------------------------------- the core against a fake Google

    private fun core(m: MockGoogle, client: Boolean = true, tokens: CloudTokens? = null, now: Long = t0): Triple<CloudCore, MemVault, MemVault> {
        val cv = MemVault(if (client) CloudClient(id, secret).toJson() else null)
        val tv = MemVault(tokens?.toJson())
        return Triple(CloudCore(cv, tv, tmp.newFolder(), CloudHttp(2_000), m.urls) { now }, cv, tv)
    }

    private fun signed(expiresAt: Long = t0 + 3_000_000, scope: String = allScopes) = CloudTokens("fake-access-1", expiresAt, "fake-refresh-1", scope, t0 - 86_400_000L)

    @Test fun exchangeStoresTheTokens() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(200, tokenJson()) }.use { m ->
            val (c, _, tv) = core(m)
            assertNull(c.exchange("code-1", "verifier-1"))
            val sent = form(m.of("/token").single().text)
            assertEquals("code-1", sent["code"]); assertEquals("verifier-1", sent["code_verifier"]); assertEquals(secret, sent["client_secret"])
            assertEquals("application/x-www-form-urlencoded", m.of("/token").single().headers["content-type"])
            assertEquals("fake-refresh-1", CloudTokens.fromJson(tv.value!!)!!.refresh)
        }
    }

    @Test fun exchangeWithAWrongClientSaysSo() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(401, "{\"error\":\"invalid_client\",\"error_description\":\"Unauthorized\"}") }.use { m ->
            val (c, _, tv) = core(m)
            assertEquals(CloudError.Client, c.exchange("code-1", "v"))
            assertNull(tv.value)
        }
    }

    @Test fun exchangeWithoutClient() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(200, tokenJson()) }.use { m ->
            val (c, _, _) = core(m, client = false)
            assertEquals(CloudError.NotSetUp, c.exchange("code", "v"))
            assertTrue(m.reqs.isEmpty())
        }
    }

    @Test fun saveClientChecksTheShape() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(200, "{}") }.use { m ->
            val (c, cv, _) = core(m, client = false)
            assertEquals(CloudError.BadClient, c.saveClient("not-a-client", secret))
            assertNull(cv.value)
            assertNull(c.saveClient(" $id ", " $secret "))
            assertEquals(id, c.client()!!.id)
        }
    }

    @Test fun accessRefreshesWhenNearlyEnded() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(200, tokenJson("fake-access-2", null, null)) }.use { m ->
            val (c, _, tv) = core(m, tokens = signed(expiresAt = t0 + 30_000))
            assertEquals("fake-access-2", c.access().v)
            assertEquals("refresh_token", form(m.of("/token").single().text)["grant_type"])
            val kept = CloudTokens.fromJson(tv.value!!)!!
            assertEquals("fake-refresh-1", kept.refresh)
            assertEquals(t0 - 86_400_000L, kept.signedAt)
        }
    }

    @Test fun accessUsesAFreshTokenWithoutACall() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(500, "") }.use { m ->
            val (c, _, _) = core(m, tokens = signed())
            assertEquals("fake-access-1", c.access().v)
            assertTrue(m.reqs.isEmpty())
        }
    }

    @Test fun endedSignInSignsOut() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Token has been expired or revoked.\"}") }.use { m ->
            val (c, _, tv) = core(m, tokens = signed(expiresAt = t0 - 1))
            assertEquals(CloudError.Ended, c.access().err)
            assertNull(tv.value)
            assertEquals(CloudError.SignedOut, c.readings(today).err)
        }
    }

    private fun googleWith(token: String = tokenJson("fake-access-2", null, null), refuse: Set<String> = emptySet(), unauthorizedOnce: Boolean = false): MockGoogle {
        var first = unauthorizedOnce
        return MockGoogle { method, path, _ ->
            when {
                path.startsWith("/token") -> MockGoogle.Reply(200, token)
                path.startsWith("/revoke") -> MockGoogle.Reply(200, "{}")
                first && path.startsWith("/v4") -> { first = false; MockGoogle.Reply(401, "{\"error\":{\"code\":401}}") }
                path.startsWith("/v4/users/me/profile") && method == "GET" -> MockGoogle.Reply(200, profile)
                path.startsWith("/v4/users/me/dataTypes/") -> {
                    val type = path.removePrefix("/v4/users/me/dataTypes/").substringBefore('/')
                    if (type in refuse) MockGoogle.Reply(403, "{\"error\":{\"code\":403,\"status\":\"PERMISSION_DENIED\"}}")
                    else MockGoogle.Reply(200, when (type) { HealthApi.AZM -> azm; HealthApi.ZONES -> zones; HealthApi.ACTIVE -> active; else -> sedentary })
                }
                else -> MockGoogle.Reply(404, "{}")
            }
        }
    }

    @Test fun readsSevenDaysAndTheStride() {
        googleWith().use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val got = c.readings(today)
            assertNull(got.err)
            val r = got.v!!
            assertEquals(7, r.days.size)
            assertEquals(LocalDate.of(2026, 11, 30), r.days.first().date)
            assertEquals(today, r.days.last().date)
            assertEquals(34L, r.days[5].azm)
            assertEquals(712L, r.stride!!.walkMm)
            assertTrue(r.missing.isEmpty())
            assertEquals(5, m.reqs.size)
            assertTrue(m.reqs.all { it.headers["authorization"] == "Bearer fake-access-1" })
            val sent = Json.parse(m.of("/v4/users/me/dataTypes/active-zone-minutes").single().text) as J.Obj
            assertEquals(30.0, sent.obj("range")!!.obj("start")!!.obj("date")!!.num("day"))
            assertEquals(7.0, sent.obj("range")!!.obj("end")!!.obj("date")!!.num("day"))
            // kept on the phone
            assertEquals(r, c.cached())
        }
    }

    @Test fun aRefusedReadingIsNamedNotFatal() {
        googleWith(refuse = setOf(HealthApi.ZONES)).use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val r = c.readings(today).v!!
            assertEquals(1, r.missing.size)
            assertTrue(r.missing[0].startsWith("time in heart zones: Google refused (403)"))
            assertEquals(34L, r.days[5].azm)
        }
    }

    @Test fun everythingRefusedIsAnError() {
        googleWith(refuse = HealthApi.TYPES.toSet()).use { m ->
            val (c, _, _) = core(m, tokens = signed(scope = CloudSetup.SCOPE_HEALTH))
            val got = c.readings(today)
            assertNull(got.v)
            assertTrue(got.err is CloudError.Refused)
            assertNull(c.cached())
        }
    }

    @Test fun a401RefreshesOnceAndTriesAgain() {
        googleWith(unauthorizedOnce = true).use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val r = c.readings(today).v!!
            assertEquals(34L, r.days[5].azm)
            assertEquals(1, m.of("/token").size)
            assertEquals("Bearer fake-access-2", m.of("/v4").last().headers["authorization"])
        }
    }

    @Test fun offlineIsSaidPlainly() {
        val m = googleWith()
        val urls = m.urls
        m.close()
        val c = CloudCore(MemVault(CloudClient(id, secret).toJson()), MemVault(signed().toJson()), tmp.newFolder(), CloudHttp(1_000), urls) { t0 }
        assertEquals(CloudError.Offline, c.readings(today).err)
    }

    @Test fun noHealthScopeNoCall() {
        googleWith().use { m ->
            val (c, _, _) = core(m, tokens = signed(scope = CloudSetup.SCOPE_DRIVE))
            assertEquals(CloudError.NoScope, c.readings(today).err)
            assertTrue(m.reqs.isEmpty())
        }
    }

    @Test fun signOutRevokesAndForgets() {
        googleWith().use { m ->
            val (c, cv, tv) = core(m, tokens = signed())
            c.readings(today)
            c.signOut()
            assertEquals("fake-refresh-1", form(m.of("/revoke").single().text)["token"])
            assertNull(tv.value)
            assertNull(c.cached())
            assertNotNull(cv.value)
            c.removeClient()
            assertNull(cv.value)
        }
    }

    private fun zipBytes(): ByteArray = ByteArrayOutputStream().also { b ->
        ZipOutputStream(b).use { z -> z.putNextEntry(ZipEntry("README.txt")); z.write("made-up".toByteArray()); z.closeEntry() }
    }.toByteArray()

    @Test fun backupUploadsThenKeepsTheNewestSeven() {
        val listBody = "{\"files\":[" + (1..9).joinToString(",") { file(it) } + "]}"
        val zip = zipBytes()
        MockGoogle { method, path, _ ->
            when {
                path.startsWith("/upload/drive/v3/files") -> MockGoogle.Reply(200, file(9))
                path.startsWith("/drive/v3/files?") && method == "GET" -> MockGoogle.Reply(200, listBody)
                path.startsWith("/drive/v3/files/") && method == "DELETE" -> MockGoogle.Reply(204, "")
                else -> MockGoogle.Reply(404, "{}")
            }
        }.use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val got = c.backup("air-live-backup-2026-12-09-0300.zip", zip.size.toLong()) { it.write(zip) }
            assertNull(got.err)
            assertEquals("f9", got.v!!.id)
            val up = m.of("/upload").single()
            assertTrue(up.headers["content-type"]!!.startsWith("multipart/related; boundary=airlive"))
            assertEquals(up.body.size.toString(), up.headers["content-length"])
            val text = String(up.body, Charsets.ISO_8859_1)
            assertTrue(text.contains("\"parents\":[\"appDataFolder\"]"))
            assertTrue(text.contains("air-live-backup-2026-12-09-0300.zip"))
            assertTrue(text.contains(String(zip, Charsets.ISO_8859_1)))
            assertEquals(listOf("/drive/v3/files/f2", "/drive/v3/files/f1"), m.reqs.filter { it.method == "DELETE" }.map { it.path })
        }
    }

    @Test fun backupRetriesOnceAfterA401() {
        val zip = zipBytes()
        var first = true
        MockGoogle { method, path, _ ->
            when {
                path.startsWith("/token") -> MockGoogle.Reply(200, tokenJson("fake-access-2", null, null))
                path.startsWith("/upload") && first -> { first = false; MockGoogle.Reply(401, "{\"error\":{\"code\":401}}") }
                path.startsWith("/upload") -> MockGoogle.Reply(200, file(9))
                path.startsWith("/drive/v3/files?") && method == "GET" -> MockGoogle.Reply(200, "{\"files\":[${file(9)}]}")
                else -> MockGoogle.Reply(404, "{}")
            }
        }.use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val got = c.backup("air-live-backup-2026-12-09-0300.zip", zip.size.toLong()) { it.write(zip) }
            assertNull(got.err)
            assertEquals(1, m.of("/token").size)
            assertEquals("Bearer fake-access-2", m.of("/upload").last().headers["authorization"])
        }
    }

    @Test fun backupWithoutDriveScope() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(200, "{}") }.use { m ->
            val (c, _, _) = core(m, tokens = signed(scope = CloudSetup.SCOPE_HEALTH))
            assertEquals(CloudError.NoScope, c.backup("x.zip", 1) { it.write(1) }.err)
            assertEquals(CloudError.NoScope, c.list().err)
            assertTrue(m.reqs.isEmpty())
        }
    }

    @Test fun driveRefusedSaysWhichApi() {
        MockGoogle { _, _, _ -> MockGoogle.Reply(403, "{\"error\":{\"code\":403,\"message\":\"Google Drive API has not been used in project\"}}") }.use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val e = c.list().err
            assertTrue(e is CloudError.Refused)
            assertTrue(e!!.text.contains("Google Drive API"))
        }
    }

    @Test fun downloadStreamsTheBytes() {
        val zip = zipBytes()
        MockGoogle { _, path, _ -> if (path.contains("alt=media")) MockGoogle.Reply(200, zip, "application/zip") else MockGoogle.Reply(404, "{}") }.use { m ->
            val (c, _, _) = core(m, tokens = signed())
            val out = ByteArrayOutputStream()
            assertNull(c.download("f9") { it.copyTo(out) })
            assertTrue(zip.contentEquals(out.toByteArray()))
            assertEquals("/drive/v3/files/f9?alt=media", m.reqs.single().path)
        }
    }

    // ---------------------------------------------------------------- the redirect catcher

    private fun send(port: Int, line: String): String = Socket(InetAddress.getByName("127.0.0.1"), port).use { s ->
        s.getOutputStream().write("$line\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
        s.getInputStream().readBytes().toString(Charsets.UTF_8)
    }

    @Test fun catcherTakesOnlyTheRightState() {
        val latch = CountDownLatch(1)
        var got: OAuth.Redirect? = null
        val c = LoopbackCatcher(0, "state-ok", 10_000) { got = it; latch.countDown() }
        assertTrue(c.start())
        val port = c.boundPort
        val other = send(port, "GET /favicon.ico HTTP/1.1")
        assertTrue(other.startsWith("HTTP/1.1 404"))
        val wrong = send(port, "GET /?state=state-bad&code=x HTTP/1.1")
        assertTrue(wrong.startsWith("HTTP/1.1 404"))
        val ok = send(port, "GET /?state=state-ok&code=code-1&scope=a HTTP/1.1")
        assertTrue(ok.startsWith("HTTP/1.1 200"))
        assertTrue(ok.contains("href=\"airlive://signin\""))
        assertTrue(ok.contains("Signed in to Google"))
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals("code-1", got!!.code)
    }

    @Test fun catcherCancelledPage() {
        val latch = CountDownLatch(1)
        var got: OAuth.Redirect? = null
        val c = LoopbackCatcher(0, "s", 10_000) { got = it; latch.countDown() }
        assertTrue(c.start())
        val page = send(c.boundPort, "GET /?error=access_denied&state=s HTTP/1.1")
        assertTrue(page.contains("Sign-in cancelled"))
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals("access_denied", got!!.error)
    }

    @Test fun catcherTimesOutAndStops() {
        val latch = CountDownLatch(1)
        var called = false
        var got: OAuth.Redirect? = OAuth.Redirect("x", "x", null)
        val c = LoopbackCatcher(0, "s", 300) { called = true; got = it; latch.countDown() }
        assertTrue(c.start())
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertTrue(called)
        assertNull(got)
    }

    @Test fun aTakenPortIsSaid() {
        val first = LoopbackCatcher(0, "s", 2_000) { }
        assertTrue(first.start())
        val second = LoopbackCatcher(first.boundPort, "s", 2_000) { }
        assertFalse(second.start())
        first.stop()
    }

    @Test fun pagesUseNoExclamationMarks() {
        assertFalse(CloudPage.DONE.substringAfter("<body>").contains('!'))
        assertFalse(CloudPage.CANCELLED.substringAfter("<body>").contains('!'))
    }

    // ---------------------------------------------------------------- errors, privacy, the export filter

    @Test fun httpErrorsInWords() {
        assertEquals(CloudError.Ended, CloudHttp.fail(400, "{\"error\":\"invalid_grant\"}", "sign-in"))
        assertEquals(CloudError.Client, CloudHttp.fail(401, "{\"error\":\"invalid_client\"}", "sign-in"))
        assertEquals(CloudError.SignIn, CloudHttp.fail(401, "{}", "x"))
        assertEquals(CloudError.Limit, CloudHttp.fail(429, "{}", "x"))
        assertTrue(CloudHttp.fail(503, "", "x") is CloudError.Server)
        assertTrue(CloudHttp.fail(403, "", "Google Drive API").text.contains("Google Drive API is enabled"))
    }

    @Test fun privacyScreenNamesTheGoogleAccount() {
        assertTrue(PrivacyText.paragraphs.contains(CloudText.PRIVACY))
        assertTrue(CloudText.PRIVACY.contains("health.googleapis.com"))
        assertTrue(CloudText.PRIVACY.contains("hidden Air Live folder"))
    }

    @Test fun theExportNeverTakesTheCloudFiles() {
        assertTrue(ExportPlan.secret("cloud/client-secret.bin"))
        assertTrue(ExportPlan.secret("cloud/token.bin"))
        assertEquals(ExportAs.SKIP, ExportPlan.item("cloud/readings.json").how)
    }

    @Test fun accountLineWords() {
        assertEquals("Not set up · cloud-only readings and backup", accountLine(CS.ui))
        val signedIn = CS.ui.copy(out = OutUi(prefs = mapOf("i4.on" to "1"), cloud = CloudUi(clientEnd = "ient", signedIn = true, drive = true)))
        assertEquals("Signed in · backup every night", accountLine(signedIn))
        assertEquals("Client saved · not signed in", accountLine(CS.ui.copy(out = OutUi(cloud = CloudUi(clientEnd = "ient")))))
    }
}
