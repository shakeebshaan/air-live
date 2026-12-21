package app.small.airlive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * 4.1b: the AI insights on the phone: the key (encrypted with an Android Keystore key, never shown again), the
 * switches, the model list, today's answers (one per question per day) and the last 20 requests sent, all in the app's
 * private storage (left out of backup and phone-to-phone transfer by res/xml/data_rules.xml).
 * 4.14 Z8: with "Approve each request" on, every run (a tap, Ask your data, the daily read) is masked and audited, then
 * held with its exact text until Send ([AiCmd.Approve]); one not approved within 10 minutes is dropped and says so.
 */

data class AiUi(
    /** The saved key's last 4 characters (null = no key saved). The key itself is never in the state. */
    val keyEnd: String? = null,
    val on: Boolean = false,
    /** One "daily read" after the morning sleep sync. */
    val daily: Boolean = false,
    /** The What is sent screen has been read once (nothing is sent before). */
    val seenSent: Boolean = false,
    val model: String? = null,
    val models: List<String> = emptyList(),
    val loadingModels: Boolean = false,
    val keyError: String? = null,
    /** Question keys being answered now. */
    val busy: Set<String> = emptySet(),
    /** Today's answers by question key. */
    val answers: Map<String, AiAnswer> = emptyMap(),
    val errors: Map<String, String> = emptyMap(),
    /** The last 20 requests sent, newest first. */
    val sent: List<AiSent> = emptyList(),
    val leftToday: Int? = null,
    val limitToday: Int? = null,
    /** The next request (What is sent): its data part laid out, and the exact body. */
    val previewData: String? = null,
    val previewBody: String? = null,
    /** 4.14 Z8: requests waiting for Send / Don't send ("Approve each request"), oldest first. */
    val held: List<AiHeld> = emptyList(),
) {
    /** Sends are possible: a key, the switch on and What is sent read. */
    val ready: Boolean get() = keyEnd != null && on && seenSent
    val modelShown: String get() = model ?: AiPrompt.PREFER.first()
}

data class AiSent(val id: Long, val at: Long, val question: String, val body: String)

/** 4.14 Z8: one request held for approval: its question, model, data part laid out, the exact body, when it was made. */
data class AiHeld(val id: Long, val qKey: String, val question: String, val model: String, val data: String, val body: String, val at: Long) {
    /** Dropped, never sent, if not approved by then. */
    val until: Long get() = at + AiGate.HOLD_MS
}

sealed interface AiCmd {
    data class SaveKey(val key: String) : AiCmd
    data object RemoveKey : AiCmd
    data class On(val on: Boolean) : AiCmd
    data class Daily(val on: Boolean) : AiCmd
    data class Model(val id: String) : AiCmd
    data object LoadModels : AiCmd
    /** The What is sent screen opened: build the next request and mark it read. */
    data object OpenSent : AiCmd
    data class Ask(val q: AiQ) : AiCmd
    /** I2: a typed question (cleaned before anything else). */
    data class AskText(val raw: String) : AiCmd
    /** Delete one sent request (null = all). */
    data class DeleteSent(val id: Long?) : AiCmd
    /** 4.14 Z8: Send ([send] true) or Don't send for a held request. */
    data class Approve(val id: Long, val send: Boolean) : AiCmd
}

object KeyRules {
    /** A Groq key as its console gives it: "gsk_" and letters / digits, no spaces. */
    fun valid(k: String): Boolean = k.startsWith("gsk_") && k.length in 20..200 && k.none { it.isWhitespace() }
    fun end(k: String): String = k.takeLast(4)
}

interface KeyVault {
    fun save(key: String)
    fun load(): String?
    fun remove()
}

/** The key encrypted with AES-GCM under a key that never leaves the Android Keystore. */
class KeystoreVault(private val file: File, private val alias: String = "airlive_groq_key") : KeyVault {
    private fun ks(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun secret(create: Boolean): SecretKey? {
        (ks().getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return g.generateKey()
    }

    override fun save(key: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret(true))
        val ct = c.doFinal(key.toByteArray(Charsets.UTF_8))
        val iv = c.iv
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(byteArrayOf(iv.size.toByte()) + iv + ct)
        file.delete()
        tmp.renameTo(file)
    }

    override fun load(): String? {
        return try {
            val b = file.readBytes()
            val n = b[0].toInt()
            val k = secret(false) ?: return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, b.copyOfRange(1, 1 + n)))
            String(c.doFinal(b.copyOfRange(1 + n, b.size)), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }

    override fun remove() {
        file.delete()
        try { ks().deleteEntry(alias) } catch (_: Exception) {}
    }
}

/** Today's answers and the sent log as files (private storage). */
class AiStore(private val dir: File) {
    companion object { const val KEEP = 20 }
    private val answersFile = File(dir, "answers.json")
    private val sentFile = File(dir, "sent.json")

    fun answers(today: LocalDate): Map<String, AiAnswer> = try {
        ((Json.parse(answersFile.zText()) as? J.Arr)?.l ?: emptyList()).mapNotNull { a ->
            val o = a as? J.Obj ?: return@mapNotNull null
            val day = LocalDate.parse(o.str("day") ?: return@mapNotNull null)
            if (day != today) return@mapNotNull null
            AiAnswer(o.str("q") ?: return@mapNotNull null, o.str("question").orEmpty(), o.str("model").orEmpty(),
                o.arr("points")?.l?.mapNotNull { p ->
                    val po = p as? J.Obj ?: return@mapNotNull null
                    AiPoint(po.str("text").orEmpty(), po.arr("metrics")?.l?.mapNotNull { (it as? J.Str)?.v }.orEmpty(), po.arr("numbers")?.l?.mapNotNull { (it as? J.Num)?.v }.orEmpty())
                }.orEmpty(),
                o.num("dropped")?.toInt() ?: 0, o.num("at")?.toLong() ?: 0L, o.num("sent")?.toLong() ?: 0L, day)
        }.associateBy { it.qKey }
    } catch (_: Exception) { emptyMap() }

    fun saveAnswers(a: Collection<AiAnswer>) = write(answersFile, jArr(a.map { x ->
        jObj("q" to jStr(x.qKey), "question" to jStr(x.question), "model" to jStr(x.model), "dropped" to jNum(x.dropped),
            "at" to J.Num(x.at.toDouble()), "sent" to J.Num(x.sentId.toDouble()), "day" to jStr(x.day.toString()),
            "points" to jArr(x.points.map { p -> jObj("text" to jStr(p.text), "metrics" to jArr(p.metrics.map { jStr(it) }), "numbers" to jArr(p.numbers.map { jNum(it) })) }))
    }))

    fun sent(): List<AiSent> = try {
        ((Json.parse(sentFile.zText()) as? J.Arr)?.l ?: emptyList()).mapNotNull { s ->
            val o = s as? J.Obj ?: return@mapNotNull null
            AiSent(o.num("id")?.toLong() ?: return@mapNotNull null, o.num("at")?.toLong() ?: 0L, o.str("question").orEmpty(), o.str("body").orEmpty())
        }
    } catch (_: Exception) { emptyList() }

    fun saveSent(l: List<AiSent>) = write(sentFile, jArr(l.take(KEEP).map { s ->
        jObj("id" to J.Num(s.id.toDouble()), "at" to J.Num(s.at.toDouble()), "question" to jStr(s.question), "body" to jStr(s.body))
    }))

    /** Adds one request to the front of the log, keeps the newest [KEEP]. */
    fun push(l: List<AiSent>, s: AiSent): List<AiSent> = (listOf(s) + l).take(KEEP)

    private fun write(f: File, v: J) = try {
        dir.mkdirs()
        val tmp = File(f.path + ".tmp")
        SafeIo.writeAtomic(f, Json.write(v).toByteArray(), tmp)
        !tmp.exists() // false when the rename failed, as the tmp + rename it replaced returned
    } catch (_: Exception) { false }
}

class AiCtl(
    private val app: Context,
    private val scope: CoroutineScope,
    private val ui: () -> UiState,
    private val set: (AiUi) -> Unit,
    private val input: suspend (AiQ) -> AiInput?,
    private val client: GroqClient = GroqClient(),
) {
    private val dir = File(app.filesDir, "ai")
    private val vault: KeyVault = KeystoreVault(File(dir, "key.bin"))
    private val store = AiStore(dir)
    private val prefs = app.getSharedPreferences("airlive", Context.MODE_PRIVATE)
    private val zone: ZoneId get() = ZoneId.systemDefault()
    /** 4.14 Z8: requests waiting for the user's Send (10 minutes, then dropped). */
    private val gate = AiGate<AiPrep>()
    private var lastId = 0L

    private fun a(): AiUi = ui().ai
    private fun put(f: (AiUi) -> AiUi) = set(f(a()))

    fun load(): AiUi = AiUi(
        keyEnd = prefs.getString("ai_end", null)?.takeIf { File(dir, "key.bin").exists() },
        on = prefs.getBoolean("ai_on", false),
        daily = prefs.getBoolean("ai_daily", false),
        seenSent = prefs.getBoolean("ai_seen", false),
        model = prefs.getString("ai_model", null),
    ).let { it.copy(on = it.on && it.keyEnd != null && it.seenSent) }

    /** Today's answers and the sent log, read off the main thread at start. */
    fun loadFiles() {
        scope.launch {
            val today = LocalDate.now(zone)
            val (ans, sent) = withContext(Dispatchers.IO) { store.answers(today) to store.sent() }
            put { it.copy(answers = ans, sent = sent) }
        }
    }

    private fun savePrefs(u: AiUi) {
        prefs.edit().putBoolean("ai_on", u.on).putBoolean("ai_daily", u.daily).putBoolean("ai_seen", u.seenSent)
            .putString("ai_model", u.model).putString("ai_end", u.keyEnd).apply()
    }

    fun cmd(c: AiCmd) {
        when (c) {
            is AiCmd.SaveKey -> saveKey(c.key.trim())
            AiCmd.RemoveKey -> scope.launch {
                withContext(Dispatchers.IO) { vault.remove() }
                put { it.copy(keyEnd = null, on = false, models = emptyList(), keyError = null) }
                savePrefs(a())
            }
            is AiCmd.On -> {
                val u = a()
                if (c.on && (u.keyEnd == null || !u.seenSent)) return
                put { it.copy(on = c.on) }; savePrefs(a())
                // 4.14 Z8: off stops every send at once, the held ones too
                if (!c.on) a().held.forEach { approve(it.id, false) }
            }
            is AiCmd.Daily -> { put { it.copy(daily = c.on) }; savePrefs(a()) }
            is AiCmd.Model -> { put { it.copy(model = c.id) }; savePrefs(a()) }
            AiCmd.LoadModels -> loadModels()
            AiCmd.OpenSent -> {
                if (!a().seenSent) { put { it.copy(seenSent = true) }; savePrefs(a()) }
                preview()
            }
            is AiCmd.Ask -> ask(c.q)
            is AiCmd.AskText -> {
                val q = QuestionGuard.clean(c.raw, LocalDate.now(zone))
                if (q.isNotBlank()) ask(AiQ.Free(q))
            }
            is AiCmd.DeleteSent -> scope.launch {
                val l = if (c.id == null) emptyList() else a().sent.filter { it.id != c.id }
                put { it.copy(sent = l) }
                withContext(Dispatchers.IO) { store.saveSent(l) }
            }
            is AiCmd.Approve -> approve(c.id, c.send)
        }
    }

    private fun saveKey(k: String) {
        if (!KeyRules.valid(k)) { put { it.copy(keyError = "This does not look like a Groq key. Groq keys start with gsk_.") }; return }
        scope.launch {
            val ok = withContext(Dispatchers.IO) { try { vault.save(k); vault.load() == k } catch (_: Exception) { false } }
            if (!ok) { put { it.copy(keyError = "The key could not be stored on this phone.") }; return@launch }
            put { it.copy(keyEnd = KeyRules.end(k), keyError = null) }
            savePrefs(a())
            loadModels()
        }
    }

    private fun loadModels() {
        if (a().keyEnd == null || a().loadingModels || !NetGate.on) return
        put { it.copy(loadingModels = true) }
        scope.launch {
            val out = withContext(Dispatchers.IO) { vault.load()?.let { client.models(it) } }
            when (out) {
                null -> put { it.copy(loadingModels = false, keyError = "The saved key could not be read. Remove it and paste it again.") }
                is GroqClient.Out.Ok -> {
                    val ids = AiPrompt.chatModels(client.modelIds(out.resp.body))
                    put { u -> u.copy(loadingModels = false, models = ids, keyError = null,
                        model = u.model?.takeIf { it in ids } ?: AiPrompt.defaultModel(ids) ?: u.model,
                        leftToday = out.resp.leftToday ?: u.leftToday, limitToday = out.resp.limitToday ?: u.limitToday) }
                    savePrefs(a())
                }
                is GroqClient.Out.Fail -> put { it.copy(loadingModels = false, keyError = out.err.text) }
            }
        }
    }

    private fun preview() {
        scope.launch {
            val q = AiQ.Preset(AiQuestions.WEEK)
            val got = withContext(Dispatchers.Default) {
                val i = input(q) ?: return@withContext null
                AiRun.preview(q, i, a().modelShown, AiGroups.offIn(ui().out)).let { (data, body) -> Json.write(data, 2) to body }
            }
            if (got != null) put { it.copy(previewData = got.first, previewBody = got.second) }
        }
    }

    /** The morning's daily read: once a day, after last night's sleep has synced, when its switch is on. */
    fun afterSync() {
        val u = a()
        if (!u.ready || !u.daily || !NetGate.on) return
        val today = LocalDate.now(zone)
        if (prefs.getString("ai_daily_day", null) == today.toString()) return
        val night = ui().history?.sleepEnd?.atZone(zone)?.toLocalDate()
        if (night != today) return
        prefs.edit().putString("ai_daily_day", today.toString()).apply()
        ask(AiQ.Preset(AiQuestions.TODAY))
    }

    private fun ask(q: AiQ) {
        val u = a()
        if (!NetGate.on) { put { it.copy(errors = it.errors + (q.key to AiError.NoNet.text)) }; return }
        if (u.keyEnd == null) { put { it.copy(errors = it.errors + (q.key to AiError.NoKey.text)) }; return }
        if (!u.ready) { put { it.copy(errors = it.errors + (q.key to AiError.Off.text)) }; return }
        val today = LocalDate.now(zone)
        if (u.answers[q.key]?.day == today || q.key in u.busy || u.held.any { it.qKey == q.key }) return
        val model = u.modelShown
        put { it.copy(busy = it.busy + q.key, errors = it.errors - q.key) }
        scope.launch {
            val now = System.currentTimeMillis()
            // mask and audit first; 4.14 Z8: the never-send groups switched on are left out
            val off = AiGroups.offIn(ui().out)
            val prep = withContext(Dispatchers.IO) { input(q)?.let { AiRun.prepare(q, it, model, off) } }
            if (prep == null) { put { it.copy(busy = it.busy - q.key, errors = it.errors + (q.key to "Your numbers could not be read. Try again.")) }; return@launch }
            val (p, err) = prep
            if (p == null) { put { it.copy(busy = it.busy - q.key, errors = it.errors + (q.key to (err ?: AiError.BadAnswer).text)) }; return@launch }
            if (ui().out.on(AiGroups.APPROVE)) {
                // 4.14 Z8 "Approve each request": held with its exact text until Send; dropped after 10 minutes
                val id = maxOf(now, lastId + 1).also { lastId = it }
                gate.hold(id, now, p)
                put { it.copy(busy = it.busy - q.key, held = it.held + AiHeld(id, q.key, q.text, model, Json.write(p.payload, 2), p.body, now)) }
                scope.launch { delay(AiGate.HOLD_MS + 1_000L); expire() }
                return@launch
            }
            send(p, today)
        }
    }

    /** 4.14 Z8: Send or Don't send on a held request (a late Send finds it dropped and says so). */
    private fun approve(id: Long, yes: Boolean) {
        val h = a().held.firstOrNull { it.id == id } ?: return
        put { it.copy(held = it.held.filter { x -> x.id != id }) }
        if (!yes) {
            gate.drop(id)
            put { it.copy(errors = it.errors + (h.qKey to AiError.Declined.text)) }
            return
        }
        val now = System.currentTimeMillis()
        val p = gate.take(id, now)
        when {
            p == null -> put { it.copy(errors = it.errors + (h.qKey to AiError.NotApproved.text)) }
            !a().ready || !NetGate.on -> put { it.copy(errors = it.errors + (h.qKey to (if (!NetGate.on) AiError.NoNet else AiError.Off).text)) }
            else -> {
                put { it.copy(busy = it.busy + h.qKey, errors = it.errors - h.qKey) }
                scope.launch { send(p, LocalDate.now(zone)) }
            }
        }
    }

    /** 4.14 Z8: requests past their 10 minutes are dropped and say so. */
    private fun expire() {
        val gone = gate.expired(System.currentTimeMillis())
        if (gone.isEmpty()) return
        val ids = gone.map { it.id }.toSet()
        put { u ->
            val keys = u.held.filter { it.id in ids }.map { it.qKey }
            u.copy(held = u.held.filter { it.id !in ids }, errors = u.errors + keys.associateWith { AiError.NotApproved.text })
        }
    }

    /** Sends one prepared request (straight away, or after Send) and keeps the answer and the sent log. */
    private suspend fun send(p: AiPrep, today: LocalDate) {
        val q = p.q
        val now = System.currentTimeMillis()
        val out = withContext(Dispatchers.IO) {
            val key = vault.load() ?: return@withContext AiOutcome(null, AiError.NoKey, null, null, null)
            AiRun.send(p, key, client, now, now, today)
        }
        put { it.copy(busy = it.busy - q.key) }
        val sent = out.sentBody?.let { store.push(a().sent, AiSent(now, now, q.text, it)) } ?: a().sent
        put { v ->
            v.copy(
                sent = sent,
                answers = out.answer?.let { v.answers.filterValues { x -> x.day == today } + (q.key to it) } ?: v.answers,
                errors = out.error?.let { v.errors + (q.key to it.text) } ?: v.errors,
                keyError = if (out.error == AiError.Key) out.error.text else v.keyError,
                leftToday = out.leftToday ?: v.leftToday, limitToday = out.limitToday ?: v.limitToday,
            )
        }
        val ans = a().answers.values.toList()
        withContext(Dispatchers.IO) { store.saveSent(sent); store.saveAnswers(ans) }
    }
}
