package app.small.airlive

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToLong

/*
 * Air Live 4.4 the Google account: I1 cloud-only readings from the Google Health API (the numbers Google keeps only in
 * its cloud: Active Zone Minutes, time in Fitbit's heart zones, active minutes by level, sedentary time, the stride) and
 * I4 a backup of the export zip to the app's own hidden folder on the user's Google Drive. Both behind the user's own
 * Google sign-in, with an OAuth client the user makes in a free Google Cloud project of their own (the only step the app
 * cannot do): the client ID and secret are typed on the phone and kept encrypted (Android Keystore), never in the code.
 *
 * Sign-in: OAuth 2.0 authorization code with PKCE in the phone's browser; Google sends the browser back to
 * http://127.0.0.1:47615/, where [LoopbackCatcher] (CloudNet.kt) takes the code. [CloudCore] does every call (pure
 * Kotlin + java.net, tested against a fake Google); [CloudAccount] is the part of the outside hub ([Out]) that runs it
 * off the main thread and puts what the screen shows in [CloudUi] (never a token, a secret or the client ID itself).
 */

// ---------------------------------------------------------------- the fixed parts of the setup

object CloudSetup {
    const val PORT = 47615
    const val REDIRECT = "http://127.0.0.1:47615/"
    const val SCOPE_HEALTH = "https://www.googleapis.com/auth/googlehealth.activity_and_fitness.readonly"
    const val SCOPE_PROFILE = "https://www.googleapis.com/auth/googlehealth.profile.readonly"
    const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive.appdata"
    val SCOPES = listOf(SCOPE_HEALTH, SCOPE_PROFILE, SCOPE_DRIVE)

    const val AUTH = "https://accounts.google.com/o/oauth2/v2/auth"
    const val TOKEN = "https://oauth2.googleapis.com/token"
    const val REVOKE = "https://oauth2.googleapis.com/revoke"
    const val HEALTH = "https://health.googleapis.com/v4"
    const val DRIVE = "https://www.googleapis.com/drive/v3"
    const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    const val CONSOLE = "https://console.cloud.google.com/apis/credentials"

    /** Google ends a sign-in after 7 days while the Cloud project's publishing status is Testing. */
    const val TESTING_DAYS = 7L
    const val DAY_MS = 86_400_000L

    /** The steps only the user can do, once, on a computer (the account screen shows them numbered). */
    val STEPS = listOf(
        "On a computer, open console.cloud.google.com with your Google account and make a new project (free).",
        "APIs and services > Library: enable the Google Health API and the Google Drive API.",
        "Google Auth platform > Audience: External, status Testing; under Test users add your own Google address.",
        "Data access > Add or remove scopes: tick the three scopes below, then Save.",
        "Clients > Create client: type Web application; under Authorised redirect URIs add the address below.",
        "Paste the client ID and client secret here and tap Save. Then Sign in with Google.",
    )
}

object CloudRules {
    private const val ID_END = ".apps.googleusercontent.com"
    /** A Web application client ID: "<number>-<letters>.apps.googleusercontent.com", no spaces. */
    fun validId(id: String): Boolean = id.endsWith(ID_END) && id.length in 30..200 && id.none { it.isWhitespace() } && id.first().isDigit()
    fun validSecret(s: String): Boolean = s.length in 8..200 && s.none { it.isWhitespace() }
    /** The last 4 characters before ".apps.googleusercontent.com" (the screen shows only these). */
    fun idEnd(id: String): String = id.removeSuffix(ID_END).takeLast(4)
}

// ---------------------------------------------------------------- OAuth 2.0 with PKCE (RFC 7636)

object Pkce {
    private fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    /** 64 characters from 48 random bytes (RFC 7636 allows 43-128 of A-Z a-z 0-9 - . _ ~). */
    fun verifier(rnd: SecureRandom = SecureRandom()): String = ByteArray(48).also { rnd.nextBytes(it) }.let(::b64)
    /** S256: BASE64URL(SHA-256(verifier)). */
    fun challenge(verifier: String): String = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    fun state(rnd: SecureRandom = SecureRandom()): String = ByteArray(18).also { rnd.nextBytes(it) }.let(::b64)
}

object OAuth {
    /** What Google's redirect carried: a code, or an error ("access_denied"), with the state sent. */
    data class Redirect(val code: String?, val state: String?, val error: String?) {
        override fun toString() = "Redirect(code=${if (code != null) "…" else null}, error=$error)"
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }
    fun form(kv: List<Pair<String, String>>): String = kv.joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    /** The sign-in page's address: offline access (a refresh token) and the consent page every time. */
    fun authUrl(clientId: String, challenge: String, state: String, scopes: List<String> = CloudSetup.SCOPES, redirect: String = CloudSetup.REDIRECT, base: String = CloudSetup.AUTH): String =
        base + "?" + form(listOf(
            "client_id" to clientId, "redirect_uri" to redirect, "response_type" to "code", "scope" to scopes.joinToString(" "),
            "code_challenge" to challenge, "code_challenge_method" to "S256", "state" to state,
            "access_type" to "offline", "prompt" to "consent",
        ))

    fun codeBody(c: CloudClient, code: String, verifier: String, redirect: String = CloudSetup.REDIRECT): String = form(listOf(
        "code" to code, "client_id" to c.id, "client_secret" to c.secret, "redirect_uri" to redirect,
        "grant_type" to "authorization_code", "code_verifier" to verifier,
    ))

    fun refreshBody(c: CloudClient, refresh: String): String = form(listOf(
        "client_id" to c.id, "client_secret" to c.secret, "refresh_token" to refresh, "grant_type" to "refresh_token",
    ))

    fun revokeBody(token: String): String = form(listOf("token" to token))

    /** Reads the browser's request line ("GET /?state=..&code=.. HTTP/1.1"); null = not a redirect to "/". */
    fun parseRedirect(requestLine: String): Redirect? {
        val p = requestLine.trim().split(' ')
        if (p.size < 2 || p[0] != "GET") return null
        val target = p[1]
        if (target.substringBefore('?') != "/") return null
        val q = target.substringAfter('?', "")
        if (q.isEmpty()) return null
        val m = q.split('&').filter { it.isNotEmpty() }.associate { kv -> dec(kv.substringBefore('=')) to dec(kv.substringAfter('=', "")) }
        return Redirect(m["code"]?.takeIf { it.isNotEmpty() }, m["state"], m["error"]?.takeIf { it.isNotEmpty() })
    }
}

/** The user's OAuth client (kept encrypted; the screen sees only [CloudRules.idEnd]). */
class CloudClient(val id: String, val secret: String) {
    fun toJson(): String = Json.write(jObj("id" to jStr(id), "secret" to jStr(secret)))
    override fun toString() = "CloudClient(…${CloudRules.idEnd(id)})"

    companion object {
        fun fromJson(s: String): CloudClient? = try {
            val o = Json.parse(s) as? J.Obj
            val id = o?.str("id"); val sec = o?.str("secret")
            if (id.isNullOrEmpty() || sec.isNullOrEmpty()) null else CloudClient(id, sec)
        } catch (_: Exception) { null }
    }
}

/** The sign-in's tokens (kept encrypted). [signedAt] = when the user last agreed on Google's page. */
class CloudTokens(val access: String, val expiresAt: Long, val refresh: String?, val scope: String, val signedAt: Long) {
    val scopes: Set<String> get() = scope.split(' ').filter { it.isNotBlank() }.toSet()
    fun has(s: String) = s in scopes
    /** When Google ends the sign-in while the project is in Testing. */
    val endsAt: Long get() = signedAt + CloudSetup.TESTING_DAYS * CloudSetup.DAY_MS

    fun toJson(): String = Json.write(jObj(
        "access" to jStr(access), "expiresAt" to jNum(expiresAt.toDouble()), "refresh" to (refresh?.let(::jStr) ?: J.Null),
        "scope" to jStr(scope), "signedAt" to jNum(signedAt.toDouble()),
    ))
    override fun toString() = "CloudTokens(scopes=${scopes.size}, signedAt=$signedAt)"

    companion object {
        fun fromJson(s: String): CloudTokens? = try {
            val o = Json.parse(s) as? J.Obj ?: throw Json.Bad("not an object")
            CloudTokens(o.str("access")!!, o.num("expiresAt")!!.toLong(), o.str("refresh"), o.str("scope").orEmpty(), o.num("signedAt")!!.toLong())
        } catch (_: Exception) { null }

        /** Google's token answer at [now]; a refresh answer keeps [old]'s refresh token, scopes and sign-in time. */
        fun parse(body: String, now: Long, old: CloudTokens? = null): CloudTokens? = try {
            val o = Json.parse(body) as? J.Obj
            val access = o?.str("access_token")
            if (o == null || access.isNullOrEmpty()) null
            else CloudTokens(
                access = access,
                expiresAt = now + ((o.num("expires_in") ?: 3599.0) * 1000).toLong(),
                refresh = o.str("refresh_token") ?: old?.refresh,
                scope = o.str("scope") ?: old?.scope.orEmpty(),
                signedAt = if (o.str("refresh_token") != null || old == null) now else old.signedAt,
            )
        } catch (_: Exception) { null }
    }
}

// ---------------------------------------------------------------- I1: the readings

/** One day of the cloud-only readings (null / empty = Google had none for it). */
data class CloudDay(
    val date: LocalDate,
    val azmFatBurn: Long? = null,
    val azmCardio: Long? = null,
    val azmPeak: Long? = null,
    /** Seconds in Fitbit's heart zones: LIGHT, MODERATE, VIGOROUS, PEAK. */
    val zoneS: Map<String, Long> = emptyMap(),
    /** Active minutes by level: LIGHT, MODERATE, VIGOROUS. */
    val activeMin: Map<String, Long> = emptyMap(),
    val sedentaryS: Long? = null,
) {
    /** Active Zone Minutes as Google counts them (each zone's sum already counts cardio and peak minutes double). */
    val azm: Long? get() = if (azmFatBurn == null && azmCardio == null && azmPeak == null) null else (azmFatBurn ?: 0) + (azmCardio ?: 0) + (azmPeak ?: 0)
    val empty: Boolean get() = azm == null && zoneS.isEmpty() && activeMin.isEmpty() && sedentaryS == null
}

/** The strides in the user's Google Health profile, in millimetres. */
data class CloudStride(val walkAutoMm: Long? = null, val walkSetMm: Long? = null, val runAutoMm: Long? = null, val runSetMm: Long? = null) {
    /** The stride the band uses: the one the user set, else the one worked out automatically. */
    val walkMm: Long? get() = walkSetMm?.takeIf { it > 0 } ?: walkAutoMm?.takeIf { it > 0 }
    val runMm: Long? get() = runSetMm?.takeIf { it > 0 } ?: runAutoMm?.takeIf { it > 0 }
    val walkSet: Boolean get() = (walkSetMm ?: 0) > 0
}

/** What one read gave: the days (oldest first), the strides, and the readings Google refused (words). */
data class CloudReadings(val at: Long, val days: List<CloudDay>, val stride: CloudStride? = null, val missing: List<String> = emptyList()) {
    fun total(f: (CloudDay) -> Long?): Long? = days.mapNotNull(f).takeIf { it.isNotEmpty() }?.sum()
    fun zoneTotal(zone: String): Long? = days.mapNotNull { it.zoneS[zone] }.takeIf { it.isNotEmpty() }?.sum()
    fun activeTotal(level: String): Long? = days.mapNotNull { it.activeMin[level] }.takeIf { it.isNotEmpty() }?.sum()
}

/** Google Health API v4: the requests and the answers' shapes (int64 values come as strings, durations as "123s"). */
object HealthApi {
    const val AZM = "active-zone-minutes"
    const val ZONES = "time-in-heart-rate-zone"
    const val ACTIVE = "active-minutes"
    const val SEDENTARY = "sedentary-period"
    val TYPES = listOf(AZM, ZONES, ACTIVE, SEDENTARY)
    /** Data from Google and Fitbit trackers only (the band), never typed-in entries. */
    const val SOURCES = "users/me/dataSourceFamilies/google-wearables"
    val ZONE_KEYS = listOf("LIGHT", "MODERATE", "VIGOROUS", "PEAK")
    val LEVEL_KEYS = listOf("LIGHT", "MODERATE", "VIGOROUS")
    /** Days read each time (active-minutes allows at most 14). */
    const val DAYS = 7L

    fun words(type: String): String = when (type) {
        AZM -> "Active Zone Minutes"
        ZONES -> "time in heart zones"
        ACTIVE -> "active minutes"
        SEDENTARY -> "sedentary time"
        else -> "the stride"
    }

    fun rollUpUrl(base: String, type: String) = "$base/users/me/dataTypes/$type/dataPoints:dailyRollUp"
    fun profileUrl(base: String) = "$base/users/me/profile"

    private fun civil(d: LocalDate) = jObj("date" to jObj("year" to jNum(d.year), "month" to jNum(d.monthValue), "day" to jNum(d.dayOfMonth)))

    /** A daily roll-up of [from] up to (not including) [toExcl]. */
    fun rollUpBody(from: LocalDate, toExcl: LocalDate): String = Json.write(jObj(
        "range" to jObj("start" to civil(from), "end" to civil(toExcl)),
        "windowSizeDays" to jNum(1),
        "dataSourceFamily" to jStr(SOURCES),
        "pageSize" to jNum(14),
    ))

    /** An int64 as Google sends it (a string, sometimes a number). */
    fun long(j: J?): Long? = when (j) {
        is J.Str -> j.v.trim().toLongOrNull() ?: j.v.trim().toDoubleOrNull()?.roundToLong()
        is J.Num -> j.v.roundToLong()
        else -> null
    }

    /** A google-duration ("3600s", "12.5s") in whole seconds. */
    fun seconds(j: J?): Long? = when (j) {
        is J.Str -> j.v.trim().removeSuffix("s").toDoubleOrNull()?.roundToLong()
        is J.Num -> j.v.roundToLong()
        else -> null
    }

    fun dateOf(o: J.Obj?): LocalDate? {
        val d = o?.obj("date") ?: return null
        val y = d.num("year")?.toInt() ?: return null
        val m = d.num("month")?.toInt() ?: return null
        val day = d.num("day")?.toInt() ?: return null
        return try { LocalDate.of(y, m, day) } catch (_: Exception) { null }
    }

    /** Puts one roll-up answer's days into [into]. Throws [Json.Bad] when the answer is not JSON. */
    fun parseRollUp(type: String, body: String, into: MutableMap<LocalDate, CloudDay>) {
        val root = Json.parse(body) as? J.Obj ?: throw Json.Bad("not an object")
        for (p in root.arr("rollupDataPoints")?.l.orEmpty()) {
            val o = p as? J.Obj ?: continue
            val d = dateOf(o.obj("civilStartTime")) ?: continue
            val day = into[d] ?: CloudDay(d)
            into[d] = when (type) {
                AZM -> o.obj("activeZoneMinutes")?.let { a ->
                    day.copy(azmFatBurn = long(a["sumInFatBurnHeartZone"]), azmCardio = long(a["sumInCardioHeartZone"]), azmPeak = long(a["sumInPeakHeartZone"]))
                } ?: day
                ZONES -> o.obj("timeInHeartRateZone")?.arr("timeInHeartRateZones")?.l?.let { zs ->
                    day.copy(zoneS = zs.mapNotNull { z ->
                        val zo = z as? J.Obj ?: return@mapNotNull null
                        val k = zo.str("heartRateZone")?.takeIf { it in ZONE_KEYS } ?: return@mapNotNull null
                        seconds(zo["duration"])?.let { k to it }
                    }.toMap())
                } ?: day
                ACTIVE -> o.obj("activeMinutes")?.arr("activeMinutesRollupByActivityLevel")?.l?.let { ls ->
                    day.copy(activeMin = ls.mapNotNull { l ->
                        val lo = l as? J.Obj ?: return@mapNotNull null
                        val k = lo.str("activityLevel")?.takeIf { it in LEVEL_KEYS } ?: return@mapNotNull null
                        long(lo["activeMinutesSum"])?.let { k to it }
                    }.toMap())
                } ?: day
                SEDENTARY -> o.obj("sedentaryPeriod")?.let { day.copy(sedentaryS = seconds(it["durationSum"])) } ?: day
                else -> day
            }
        }
    }

    fun parseProfile(body: String): CloudStride {
        val o = Json.parse(body) as? J.Obj ?: throw Json.Bad("not an object")
        return CloudStride(
            walkAutoMm = long(o["autoWalkingStrideLengthMm"]), walkSetMm = long(o["userConfiguredWalkingStrideLengthMm"]),
            runAutoMm = long(o["autoRunningStrideLengthMm"]), runSetMm = long(o["userConfiguredRunningStrideLengthMm"]),
        )
    }

    // ---- the cached copy (private storage)

    private fun n(v: Long?): J = v?.let { jNum(it.toDouble()) } ?: J.Null
    private fun map(m: Map<String, Long>): J.Obj = J.Obj(LinkedHashMap<String, J>().apply { m.forEach { (k, v) -> put(k, jNum(v.toDouble())) } })
    private fun unmap(o: J.Obj?): Map<String, Long> = o?.m?.mapNotNull { (k, v) -> (v as? J.Num)?.let { k to it.v.toLong() } }?.toMap().orEmpty()
    private fun ln(o: J.Obj, k: String): Long? = o.num(k)?.toLong()

    fun toJson(r: CloudReadings): String = Json.write(jObj(
        "at" to jNum(r.at.toDouble()),
        "days" to jArr(r.days.map { d ->
            jObj("date" to jStr(d.date.toString()), "fat" to n(d.azmFatBurn), "cardio" to n(d.azmCardio), "peak" to n(d.azmPeak),
                "zones" to map(d.zoneS), "active" to map(d.activeMin), "sed" to n(d.sedentaryS))
        }),
        "stride" to (r.stride?.let { s -> jObj("wa" to n(s.walkAutoMm), "ws" to n(s.walkSetMm), "ra" to n(s.runAutoMm), "rs" to n(s.runSetMm)) } ?: J.Null),
        "missing" to jArr(r.missing.map(::jStr)),
    ))

    fun fromJson(s: String): CloudReadings? = try {
        val o = Json.parse(s) as J.Obj
        CloudReadings(
            at = o.num("at")!!.toLong(),
            days = o.arr("days")?.l.orEmpty().mapNotNull { j ->
                val d = j as? J.Obj ?: return@mapNotNull null
                CloudDay(LocalDate.parse(d.str("date")), ln(d, "fat"), ln(d, "cardio"), ln(d, "peak"), unmap(d.obj("zones")), unmap(d.obj("active")), ln(d, "sed"))
            },
            stride = o.obj("stride")?.let { x -> CloudStride(ln(x, "wa"), ln(x, "ws"), ln(x, "ra"), ln(x, "rs")) },
            missing = o.arr("missing")?.l.orEmpty().mapNotNull { (it as? J.Str)?.v },
        )
    } catch (_: Exception) { null }
}

// ---------------------------------------------------------------- I4: Drive's hidden app folder

data class DriveFile(val id: String, val name: String, val size: Long?, val created: Long?)

object DriveApi {
    const val PREFIX = "air-live-backup-"
    const val KEEP = 7

    /** air-live-backup-2026-12-09-0310.zip */
    fun name(now: Instant, zone: ZoneId): String = PREFIX + DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.US).format(now.atZone(zone)) + ".zip"

    fun meta(name: String): String = Json.write(jObj("name" to jStr(name), "parents" to jArr(listOf(jStr("appDataFolder"))), "mimeType" to jStr("application/zip")))

    fun boundary(rnd: SecureRandom = SecureRandom()): String = "airlive" + ByteArray(12).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    fun contentType(boundary: String) = "multipart/related; boundary=$boundary"
    /** The multipart body around the zip: [head] + the zip's bytes + [tail]. */
    fun head(boundary: String, meta: String): ByteArray =
        "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/zip\r\n\r\n".toByteArray(Charsets.UTF_8)
    fun tail(boundary: String): ByteArray = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    fun uploadUrl(base: String) = "$base/files?uploadType=multipart&fields=" + enc("id,name,size,createdTime")
    fun listUrl(base: String) = "$base/files?spaces=appDataFolder&pageSize=100&orderBy=" + enc("createdTime desc") + "&fields=" + enc("files(id,name,size,createdTime)")
    fun fileUrl(base: String, id: String) = "$base/files/" + enc(id)
    fun mediaUrl(base: String, id: String) = fileUrl(base, id) + "?alt=media"

    fun parseFile(o: J.Obj): DriveFile? {
        val id = o.str("id") ?: return null
        return DriveFile(id, o.str("name").orEmpty(), HealthApi.long(o["size"]),
            o.str("createdTime")?.let { t -> try { Instant.parse(t).toEpochMilli() } catch (_: Exception) { null } })
    }

    /** The files in a list answer, newest first. Throws [Json.Bad] when the answer is not JSON. */
    fun parseList(body: String): List<DriveFile> {
        val o = Json.parse(body) as? J.Obj ?: throw Json.Bad("not an object")
        return o.arr("files")?.l.orEmpty().mapNotNull { (it as? J.Obj)?.let(::parseFile) }.sortedWith(newest)
    }

    private val newest = compareByDescending<DriveFile> { it.created ?: 0L }.thenByDescending { it.name }

    /** Air Live's own backups to delete so the newest [keep] stay (any other file in the folder is left alone). */
    fun toDelete(files: List<DriveFile>, keep: Int = KEEP): List<DriveFile> =
        files.filter { it.name.startsWith(PREFIX) && it.name.endsWith(".zip") }.sortedWith(newest).drop(keep)
}

// ---------------------------------------------------------------- the calls (blocking; [CloudAccount] runs them off the main thread)

/** Where the calls go (a fake Google in the tests). */
class CloudUrls(
    val token: String = CloudSetup.TOKEN,
    val revoke: String = CloudSetup.REVOKE,
    val health: String = CloudSetup.HEALTH,
    val drive: String = CloudSetup.DRIVE,
    val upload: String = CloudSetup.UPLOAD,
)

/** A value or the reason there is none. */
class Got<T>(val v: T?, val err: CloudError?)

class CloudCore(
    private val clientVault: KeyVault,
    private val tokenVault: KeyVault,
    private val dir: File,
    private val http: CloudHttp = CloudHttp(),
    private val urls: CloudUrls = CloudUrls(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cache get() = File(dir, "readings.json")

    fun client(): CloudClient? = clientVault.load()?.let(CloudClient::fromJson)
    fun tokens(): CloudTokens? = tokenVault.load()?.let(CloudTokens::fromJson)

    fun saveClient(id: String, secret: String): CloudError? {
        val i = id.trim(); val s = secret.trim()
        if (!CloudRules.validId(i) || !CloudRules.validSecret(s)) return CloudError.BadClient
        clientVault.save(CloudClient(i, s).toJson())
        return null
    }

    /** Removes the client, the sign-in and the cached readings from this phone. */
    fun removeClient() {
        signOut()
        clientVault.remove()
    }

    /** Swaps the redirect's code for tokens (PKCE [verifier]); null = signed in. */
    fun exchange(code: String, verifier: String): CloudError? {
        val c = client() ?: return CloudError.NotSetUp
        return when (val r = http.call("POST", urls.token, null, FORM, OAuth.codeBody(c, code, verifier).toByteArray(), "sign-in")) {
            is CloudHttp.Out.Fail -> r.err
            is CloudHttp.Out.Ok -> {
                val t = CloudTokens.parse(r.resp.body, now()) ?: return CloudError.BadAnswer
                if (t.refresh == null) return CloudError.BadAnswer
                tokenVault.save(t.toJson())
                null
            }
        }
    }

    /** A fresh access token: refreshed when it ends within a minute (or [force]). An ended sign-in signs out. */
    @Synchronized
    fun access(force: Boolean = false): Got<String> {
        val c = client() ?: return Got(null, CloudError.NotSetUp)
        val t = tokens() ?: return Got(null, CloudError.SignedOut)
        if (!force && t.expiresAt - now() > 60_000) return Got(t.access, null)
        val refresh = t.refresh ?: return Got(null, CloudError.SignIn)
        return when (val r = http.call("POST", urls.token, null, FORM, OAuth.refreshBody(c, refresh).toByteArray(), "sign-in")) {
            is CloudHttp.Out.Fail -> {
                if (r.err == CloudError.Ended) tokenVault.remove()
                Got(null, r.err)
            }
            is CloudHttp.Out.Ok -> {
                val n = CloudTokens.parse(r.resp.body, now(), t) ?: return Got(null, CloudError.BadAnswer)
                tokenVault.save(n.toJson())
                Got(n.access, null)
            }
        }
    }

    /** One call with the access token; a 401 refreshes the token once and tries again. */
    private fun authed(call: (String) -> CloudHttp.Out): CloudHttp.Out {
        val a = access()
        val tok = a.v ?: return CloudHttp.Out.Fail(a.err ?: CloudError.SignedOut)
        val first = call(tok)
        if (first is CloudHttp.Out.Fail && first.err == CloudError.SignIn) {
            val b = access(force = true)
            val again = b.v ?: return CloudHttp.Out.Fail(b.err ?: CloudError.SignIn)
            return call(again)
        }
        return first
    }

    /** Signs out: asks Google to revoke the sign-in (best effort) and deletes the tokens and the cached readings. */
    fun signOut() {
        tokens()?.let { t -> http.call("POST", urls.revoke, null, FORM, OAuth.revokeBody(t.refresh ?: t.access).toByteArray(), "sign-in") }
        tokenVault.remove()
        cache.delete()
    }

    fun cached(): CloudReadings? = try { cache.takeIf { it.exists() }?.zText()?.let(HealthApi::fromJson) } catch (_: Exception) { null }

    /**
     * I1: the last [HealthApi.DAYS] days up to [today] (the user's dates) and the strides. A reading Google refuses is
     * named in [CloudReadings.missing]; the read fails only when nothing came back.
     */
    fun readings(today: LocalDate): Got<CloudReadings> {
        val t = tokens() ?: return Got(null, CloudError.SignedOut)
        if (!t.has(CloudSetup.SCOPE_HEALTH)) return Got(null, CloudError.NoScope)
        val from = today.minusDays(HealthApi.DAYS - 1)
        val days = sortedMapOf<LocalDate, CloudDay>()
        val missing = ArrayList<String>()
        var hard: CloudError? = null
        var soft: CloudError? = null
        var got = 0
        val body = HealthApi.rollUpBody(from, today.plusDays(1)).toByteArray()
        for (type in HealthApi.TYPES) {
            when (val r = authed { tok -> http.call("POST", HealthApi.rollUpUrl(urls.health, type), tok, JSON, body) }) {
                is CloudHttp.Out.Ok -> try { HealthApi.parseRollUp(type, r.resp.body, days); got++ } catch (_: Exception) { missing += "${HealthApi.words(type)}: ${CloudError.BadAnswer.text}" }
                is CloudHttp.Out.Fail -> {
                    if (r.err is CloudError.Refused || r.err is CloudError.Server) { missing += "${HealthApi.words(type)}: ${r.err.text}"; soft = soft ?: r.err }
                    else { hard = r.err; break } // signed out, offline, timed out: the rest would fail the same way
                }
            }
        }
        hard?.let { return Got(null, it) }
        var stride: CloudStride? = null
        if (t.has(CloudSetup.SCOPE_PROFILE)) {
            when (val r = authed { tok -> http.call("GET", HealthApi.profileUrl(urls.health), tok) }) {
                is CloudHttp.Out.Ok -> try { stride = HealthApi.parseProfile(r.resp.body); got++ } catch (_: Exception) { missing += "the stride: ${CloudError.BadAnswer.text}" }
                is CloudHttp.Out.Fail -> missing += "the stride: ${r.err.text}"
            }
        } else missing += "the stride: ${CloudError.NoScope.text}"
        if (got == 0) return Got(null, soft ?: CloudError.BadAnswer)
        val out = CloudReadings(now(), (0 until HealthApi.DAYS).map { from.plusDays(it) }.map { d -> days[d] ?: CloudDay(d) }, stride, missing)
        try { dir.mkdirs(); cache.zWrite(HealthApi.toJson(out)) } catch (_: Exception) {}
        return Got(out, null)
    }

    /** I4: the backups in the hidden app folder, newest first. */
    fun list(): Got<List<DriveFile>> {
        val t = tokens() ?: return Got(null, CloudError.SignedOut)
        if (!t.has(CloudSetup.SCOPE_DRIVE)) return Got(null, CloudError.NoScope)
        return when (val r = authed { tok -> http.call("GET", DriveApi.listUrl(urls.drive), tok, what = "Google Drive API") }) {
            is CloudHttp.Out.Fail -> Got(null, r.err)
            is CloudHttp.Out.Ok -> try { Got(DriveApi.parseList(r.resp.body), null) } catch (_: Exception) { Got(null, CloudError.BadAnswer) }
        }
    }

    /**
     * I4: uploads [length] bytes of zip written by [write] as [name], then deletes Air Live's backups beyond the newest
     * [DriveApi.KEEP]. Returns the uploaded file.
     */
    fun backup(name: String, length: Long, write: (OutputStream) -> Unit): Got<DriveFile> {
        val t = tokens() ?: return Got(null, CloudError.SignedOut)
        if (!t.has(CloudSetup.SCOPE_DRIVE)) return Got(null, CloudError.NoScope)
        val b = DriveApi.boundary()
        val head = DriveApi.head(b, DriveApi.meta(name))
        val tail = DriveApi.tail(b)
        val r = authed { tok ->
            http.upload(DriveApi.uploadUrl(urls.upload), tok, DriveApi.contentType(b), head.size + length + tail.size, { o -> o.write(head); write(o); o.write(tail) })
        }
        val file = when (r) {
            is CloudHttp.Out.Fail -> return Got(null, r.err)
            is CloudHttp.Out.Ok -> (try { (Json.parse(r.resp.body) as? J.Obj)?.let(DriveApi::parseFile) } catch (_: Exception) { null })
                ?: DriveFile("", name, length, now())
        }
        list().v?.let { all -> for (old in DriveApi.toDelete(all)) authed { tok -> http.call("DELETE", DriveApi.fileUrl(urls.drive, old.id), tok, what = "Google Drive API") } }
        return Got(file, null)
    }

    /** I4: one backup's bytes into [sink]. */
    fun download(id: String, sink: (InputStream) -> Unit): CloudError? {
        val t = tokens() ?: return CloudError.SignedOut
        if (!t.has(CloudSetup.SCOPE_DRIVE)) return CloudError.NoScope
        return (authed { tok -> http.download(DriveApi.mediaUrl(urls.drive, id), tok, sink) } as? CloudHttp.Out.Fail)?.err
    }

    companion object {
        const val FORM = "application/x-www-form-urlencoded"
        const val JSON = "application/json; charset=UTF-8"
    }
}

// ---------------------------------------------------------------- what the screen sees

/** I1 / I4 on screen. Never a token, the secret or the client ID: only the ID's last 4 characters. */
data class CloudUi(
    val clientEnd: String? = null,
    val signedIn: Boolean = false,
    val signedAt: Long? = null,
    /** When Google ends the sign-in (Testing: 7 days after it). */
    val endsAt: Long? = null,
    val health: Boolean = false,
    val profile: Boolean = false,
    val drive: Boolean = false,
    /** The browser shows Google's page; the app waits for the redirect. */
    val waiting: Boolean = false,
    /** A call is running ("Reading from Google…"). */
    val busy: String? = null,
    val error: String? = null,
    val readings: CloudReadings? = null,
    val backups: List<DriveFile>? = null,
    val backingUp: Boolean = false,
    val lastBackupAt: Long? = null,
    val lastBackupName: String? = null,
    val lastBackupBytes: Long? = null,
    /** A short done line ("Saved to Downloads > Air Live"). */
    val note: String? = null,
) {
    /**
     * Round 7 C-173: Delete all took the cached readings (cloud/readings.json, AppFiles.PRIVATE_FILES): the screen drops the
     * ones it holds too, so it never shows what was just deleted. The sign-in and the client are settings and stay; the
     * backups are in Drive, not on this phone.
     */
    fun cleared(): CloudUi = copy(readings = null, busy = null, error = null, note = null)

    companion object {
        /** The state from what is kept on the phone. */
        fun of(client: CloudClient?, tokens: CloudTokens?, readings: CloudReadings?, old: CloudUi = CloudUi()): CloudUi = old.copy(
            clientEnd = client?.let { CloudRules.idEnd(it.id) },
            signedIn = client != null && tokens != null,
            signedAt = tokens?.signedAt,
            endsAt = tokens?.endsAt,
            health = tokens?.has(CloudSetup.SCOPE_HEALTH) == true,
            profile = tokens?.has(CloudSetup.SCOPE_PROFILE) == true,
            drive = tokens?.has(CloudSetup.SCOPE_DRIVE) == true,
            readings = if (tokens != null) readings ?: old.readings else null,
            backups = if (tokens != null) old.backups else null,
        )
    }
}

sealed interface CloudCmd {
    /** Read the cloud-only readings now. */
    data object Refresh : CloudCmd
    /** The account screen opened: read what is older than an hour. */
    data object Opened : CloudCmd
    class SaveClient(val id: String, val secret: String) : CloudCmd { override fun toString() = "SaveClient(…)" }
    data object RemoveClient : CloudCmd
    data object SignIn : CloudCmd
    data object CancelSignIn : CloudCmd
    data object SignOut : CloudCmd
    data object BackupNow : CloudCmd
    data class Nightly(val on: Boolean) : CloudCmd
    data object ListBackups : CloudCmd
    data class Download(val id: String, val name: String) : CloudCmd
    data object Dismiss : CloudCmd
    /** Round 7 C-173: Delete all ran: drop the readings held in memory (the cached file went with the rest). */
    data object Cleared : CloudCmd
}

/** The words the privacy screen and the account screen share. */
object CloudText {
    const val PRIVACY = "Google account (Settings > Google account, off until you set it up): with an OAuth client you make in your own " +
        "free Google Cloud project and your sign-in on Google's page, Air Live asks Google for your account's cloud-only readings " +
        "(health.googleapis.com: Active Zone Minutes, time in heart zones, active minutes, sedentary time and stride, read-only, from " +
        "your band's data) when you open that screen or tap Refresh, at most once an hour, and keeps a copy on this phone. Cloud backup " +
        "uploads the same zip as Export everything to a hidden Air Live folder in your own Google Drive (googleapis.com, the app folder " +
        "only: Air Live cannot see your other Drive files), on your tap or once a night on Wi-Fi while charging, keeping the newest 7. " +
        "Nothing goes to Air Live's makers or anyone else. The client ID, secret and sign-in are kept encrypted on this phone (Android " +
        "Keystore), never in an export or a backup; Sign out asks Google to end the sign-in and deletes it here."
    const val SOURCE = "From Google Health: your band's data in Google's cloud, worked out by Google with Fitbit's zones and rules (not Air Live's)."
}

// ---------------------------------------------------------------- the part of the outside hub

/** The 4.4 Google account part of the [Out] hub. */
object CloudAccount : OutPart {
    private var app: Context? = null
    private var core: CloudCore? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "airlive-cloud").apply { isDaemon = true } } }
    private var catcher: LoopbackCatcher? = null
    private var verifier: String? = null
    @Volatile private var stride: Double? = null

    /** The walking stride from the user's Google Health profile (metres), once read; null = not signed in / not read.
     *  C19 indoor pace uses it until a calibration walk is done. */
    fun walkStrideM(): Double? = stride

    private fun ui(): CloudUi = Out.state.cloud
    private fun put(f: (CloudUi) -> CloudUi) = Out.set { it.copy(cloud = f(it.cloud)) }
    private fun bg(job: () -> Unit) = worker.execute { try { job() } catch (_: Exception) {} }
    private fun recheck() = main.post { Out.recheck() }

    /** The core for this phone (the job may start it without the app's screen). */
    fun core(ctx: Context): CloudCore = core ?: CloudDroid.core(ctx.applicationContext ?: ctx).also { core = it }

    override fun init(app: Context) {
        this.app = app
        val last = Out.pref("i4.last")?.split('|')
        put { it.copy(lastBackupAt = last?.getOrNull(0)?.toLongOrNull(), lastBackupName = last?.getOrNull(1), lastBackupBytes = last?.getOrNull(2)?.toLongOrNull()) }
        bg { reload(app) }
    }

    /** Re-reads the client, the sign-in and the cached readings into the screen's state (worker thread). */
    private fun reload(ctx: Context) {
        val c = core(ctx)
        val r = c.cached()
        stride = r?.stride?.walkMm?.let { it / 1000.0 }
        val cl = c.client(); val t = c.tokens()
        put { CloudUi.of(cl, t, r, it) }
    }

    override fun holds(s: UiState): String? = if (s.out.cloud.waiting) "Google sign-in" else null

    override fun stopHolds() { cancelSignIn() }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        val x = (c as? OutCmd.Cloud)?.c ?: return
        when (x) {
            is CloudCmd.SaveClient -> bg {
                val err = core(a).saveClient(x.id, x.secret)
                put { it.copy(error = err?.text, note = if (err == null) "Client saved, encrypted on this phone." else null) }
                reload(a)
            }
            // C-50 (a) (critic round 2): signed out or client removed = the nightly backup job is cancelled (it was left
            // scheduled and built the whole zip each night before failing); signing in again schedules it (below)
            CloudCmd.RemoveClient -> { cancelSignIn(); BackupJob.schedule(a, false); bg { core(a).removeClient(); stride = null; put { CloudUi(lastBackupAt = it.lastBackupAt, lastBackupName = it.lastBackupName, lastBackupBytes = it.lastBackupBytes) }; reload(a) } }
            CloudCmd.SignIn -> signIn(a)
            CloudCmd.CancelSignIn -> cancelSignIn()
            CloudCmd.SignOut -> bg { BackupJob.schedule(a, false); core(a).signOut(); stride = null; put { it.copy(readings = null, backups = null, error = null, note = "Signed out. The sign-in was deleted from this phone.") }; reload(a) }
            CloudCmd.Refresh -> read(a, force = true)
            CloudCmd.Opened -> {
                val u = ui()
                if (u.signedIn) {
                    if (u.health && (u.readings == null || System.currentTimeMillis() - u.readings.at > 3_600_000L)) read(a, force = false)
                    if (u.drive && u.backups == null) listBackups(a)
                }
            }
            CloudCmd.BackupNow -> bg { CloudDroid.backupBlocking(a, night = false) }
            is CloudCmd.Nightly -> {
                Out.setPref("i4.on", if (x.on) "1" else null)
                BackupJob.schedule(a, x.on && ui().signedIn)
            }
            CloudCmd.ListBackups -> listBackups(a)
            is CloudCmd.Download -> bg { CloudDroid.download(a, x.id, x.name) }
            CloudCmd.Dismiss -> put { it.copy(error = null, note = null) }
            CloudCmd.Cleared -> { stride = null; put { it.cleared() } }
        }
    }

    private fun read(a: Context, force: Boolean) {
        if (ui().busy != null) return
        put { it.copy(busy = "Reading from Google…", error = null, note = null) }
        bg {
            val got = core(a).readings(LocalDate.now())
            got.v?.stride?.walkMm?.let { stride = it / 1000.0 }
            put { it.copy(busy = null, readings = got.v ?: it.readings, error = got.err?.text) }
            if (got.err == CloudError.Ended || got.err == CloudError.SignedOut) reload(a)
        }
    }

    private fun listBackups(a: Context) = bg {
        val got = core(a).list()
        put { it.copy(backups = got.v ?: it.backups, error = got.err?.text ?: it.error) }
    }

    /** Opens Google's page in the phone's browser and waits up to 5 minutes for the redirect on 127.0.0.1. */
    private fun signIn(a: Context) {
        cancelSignIn()
        bg {
            val client = core(a).client()
            if (client == null) { put { it.copy(error = CloudError.NotSetUp.text) }; return@bg }
            val v = Pkce.verifier()
            val state = Pkce.state()
            val self = arrayOfNulls<LoopbackCatcher>(1)
            val me = LoopbackCatcher(CloudSetup.PORT, state) { r -> main.post { onRedirect(a, self[0], r) } }
            self[0] = me
            if (!me.start()) { put { it.copy(error = CloudError.PortBusy.text) }; return@bg }
            main.post {
                catcher = me
                verifier = v
                if (!CloudDroid.openBrowser(a, OAuth.authUrl(client.id, Pkce.challenge(v), state))) {
                    me.stop()
                    catcher = null
                    put { it.copy(waiting = false, error = CloudError.NoBrowser.text) }
                } else put { it.copy(waiting = true, error = null, note = null) }
                Out.recheck()
            }
        }
    }

    private fun cancelSignIn() {
        val c = catcher ?: return
        catcher = null
        verifier = null
        c.stop()
        put { it.copy(waiting = false) }
        recheck()
    }

    private fun onRedirect(a: Context, from: LoopbackCatcher?, r: OAuth.Redirect?) {
        if (from == null || from !== catcher) return // an old or cancelled sign-in
        val v = verifier
        catcher = null
        verifier = null
        put { it.copy(waiting = false) }
        Out.recheck()
        when {
            r == null -> put { it.copy(error = CloudError.NoAnswer.text) }
            r.code == null || v == null -> put { it.copy(error = CloudError.Denied.text) }
            else -> {
                put { it.copy(busy = "Finishing the sign-in…") }
                bg {
                    val err = core(a).exchange(r.code, v)
                    put { it.copy(busy = null, error = err?.text, note = if (err == null) "Signed in to Google." else null) }
                    reload(a)
                    if (err == null) {
                        main.post {
                            if (ui().health) read(a, force = true)
                            if (ui().drive) listBackups(a)
                            if (Out.on("i4.on")) BackupJob.schedule(a, true)
                        }
                    }
                }
            }
        }
    }

    /** The page after Google's sign-in links back here (airlive://signin): show the account screen. */
    override fun open(app: Context, action: String?, data: Uri?): Boolean {
        if (data?.scheme != CloudPage.BACK.substringBefore(':') || data.host != "signin") return false
        Engine.get(app).goScreen(0, "settings-account")
        return true
    }

    /** The job and the worker share this: the last backup's line, kept in the outside prefs. */
    fun backedUp(at: Long, name: String, bytes: Long) {
        Out.setPref("i4.last", "$at|$name|$bytes")
        put { it.copy(lastBackupAt = at, lastBackupName = name, lastBackupBytes = bytes) }
    }

    fun state(f: (CloudUi) -> CloudUi) = put(f)
}
