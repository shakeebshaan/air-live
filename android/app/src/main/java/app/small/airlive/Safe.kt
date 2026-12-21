package app.small.airlive

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.io.StringReader
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.Key
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Air Live 4.14 fork A: Z1 the stored history encrypted on the phone, W4 one password-protected backup file.
 *
 * Z1: every read and write line of the history stores (Archive.kt: day lines and the band's minutes; HeartData.kt: notes on
 * the heart graph, live HRV, kept lanes; HeartDay.kt: live heart seconds; History.kt: the long-chart rollups) goes through
 * [SafeIo]. With Z1 off it writes exactly the bytes it always wrote. With Z1 on each write is one or more sealed records
 * ([SafeRec]: a 4-byte mark that starts with 0xFF, which no plain store file can start with, a version byte, a new random
 * 12-byte IV, the length, then AES-256-GCM ciphertext with its 16-byte tag), so a reader tells plain from encrypted per file,
 * a folder half way through switching reads fine, and an append stays an append (the live heart seconds add a patch record a
 * minute). The key lives in the Android Keystore (SafeAndroid.kt); tests use a key in memory behind the same [GcmKey].
 *
 * W4: [SafeFile] is the container (mark, version, PBKDF2-HMAC-SHA256 rounds, random salt, base nonce, then AES-256-GCM over
 * a zip in 1 MB parts, each with its own tag and its place in the file bound in, the last one marked last); [SafeBackup]
 * writes it from the stores (decrypted when Z1 is on), [SafeRestore] reads it whole into a staging folder first (a wrong
 * password or a damaged file writes nothing) and then adds only what this phone lacks. Pure java.io and javax.crypto: tested
 * off the phone.
 */

// ================================================================================================= state and commands

enum class Z1Phase(val word: String) { OFF("Off"), ENCRYPTING("Encrypting"), ON("On"), DECRYPTING("Turning off"), LOST("Key lost") }

/** One store Z1 covers, as the screen lists it: its files, how many of them are encrypted, their bytes. */
data class SafeGroup(val id: String, val name: String, val files: Int, val sealed: Int, val bytes: Long)

/** Z1: the phone's key no longer opens the history: what happened, the files set aside (unreadable), when. */
data class LostKey(val why: String, val files: Int, val bytes: Long, val atMs: Long) {
    fun line(): String = listOf(why.replace('|', ' ').replace('\n', ' '), files, bytes, atMs).joinToString("|")

    companion object {
        fun parse(s: String): LostKey? = s.trim().split('|').takeIf { it.size == 4 }?.let { p ->
            try { LostKey(p[0], p[1].toInt(), p[2].toLong(), p[3].toLong()) } catch (_: Exception) { null }
        }
    }
}

/** Z1 measured on this phone: reading the last [days] days' history files ([files], [bytes]) took [totalMs], [openMs] of it
 *  opening the encryption. */
data class SafeSpeed(val days: Int, val files: Int, val bytes: Long, val totalMs: Double, val openMs: Double, val atMs: Long) {
    fun line(): String = String.format(Locale.US, "%d,%d,%d,%.2f,%.2f,%d", days, files, bytes, totalMs, openMs, atMs)

    companion object {
        fun parse(s: String): SafeSpeed? = s.trim().split(',').takeIf { it.size == 6 }?.let { p ->
            try { SafeSpeed(p[0].toInt(), p[1].toInt(), p[2].toLong(), p[3].toDouble(), p[4].toDouble(), p[5].toLong()) } catch (_: Exception) { null }
        }
    }
}

/** W4: the last backup file made: when, its size, the files in it and the day lines. */
data class BackupMade(val atMs: Long, val bytes: Long, val files: Int, val days: Int) {
    fun line(): String = "$atMs,$bytes,$files,$days"

    companion object {
        fun parse(s: String): BackupMade? = s.trim().split(',').takeIf { it.size == 4 }?.let { p ->
            try { BackupMade(p[0].toLong(), p[1].toLong(), p[2].toInt(), p[3].toInt()) } catch (_: Exception) { null }
        }
    }
}

/** W4: what one restore added, and what it left as this phone had it. */
data class Restored(
    val atMs: Long = 0,
    /** Day lines added (days this phone did not have). */
    val days: Int = 0,
    /** Days in the file this phone already had: the phone's line stayed. */
    val daysKept: Int = 0,
    /** Per-day files added (the band's minutes, kept lanes, live heart seconds, live HRV). */
    val dayFiles: Int = 0,
    val notes: Int = 0,
    val dayNotes: Int = 0,
    val recordings: Int = 0,
    val trails: Int = 0,
    /** The other parts' files this phone lacks, added at the app's next start. */
    val parts: Int = 0,
    /** Names in the file this version does not read (left out). */
    val skipped: Int = 0,
    /** 6.0 C-141: lines added to logs this phone also has (heart tests, recovery tests, places, the parts' logs by time). */
    val logLines: Int = 0,
    /** 6.0 C-141: files this phone also has that are not logs joined line by line: kept as the phone had them (their paths). */
    val keptFiles: List<String> = emptyList(),
) {
    val added: Int get() = days + dayFiles + notes + dayNotes + recordings + trails + parts + logLines

    fun line(): String = (listOf(atMs, days, daysKept, dayFiles, notes, dayNotes, recordings, trails, parts, skipped, logLines) + keptFiles.joinToString(";")).joinToString(",")

    /** 6.0 C-141: "2 files kept as this phone had them: records/bp.csv, exp/runs.csv" (at most [max] named); null with none. */
    fun keptWords(max: Int = 4): String? {
        if (keptFiles.isEmpty()) return null
        val n = keptFiles.size
        val named = keptFiles.take(max).joinToString(", ") + if (n > max) " and ${n - max} more" else ""
        return "$n ${if (n == 1) "file" else "files"} kept as this phone had ${if (n == 1) "it" else "them"}: $named"
    }

    companion object {
        fun parse(s: String): Restored? = s.trim().split(',').takeIf { it.size == 10 || it.size == 12 }?.let { p ->
            try {
                Restored(
                    p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toInt(), p[4].toInt(), p[5].toInt(), p[6].toInt(), p[7].toInt(), p[8].toInt(), p[9].toInt(),
                    p.getOrNull(10)?.toInt() ?: 0, p.getOrNull(11)?.split(';')?.filter { it.isNotBlank() }.orEmpty(),
                )
            } catch (_: Exception) { null }
        }
    }
}

data class SafeUi(
    val ready: Boolean = false,
    /** Z1 now. */
    val phase: Z1Phase = Z1Phase.OFF,
    /** Where the key lives ("StrongBox", "TEE" ...); null = no key on this phone. */
    val where: String? = null,
    /** Why that place (StrongBox missing, or too slow in the test), said under it. */
    val whereWhy: String? = null,
    /** The background rewrite: files done of [total] (0 of 0 = none running). */
    val done: Int = 0,
    val total: Int = 0,
    /** The covered stores and how far each is encrypted. */
    val groups: List<SafeGroup> = emptyList(),
    val lost: LostKey? = null,
    val speed: SafeSpeed? = null,
    /** W4: what runs now ("Making the backup file", "Reading the backup file") and its bytes so far; null = nothing. */
    val busy: String? = null,
    val busyBytes: Long = 0,
    val made: BackupMade? = null,
    val restored: Restored? = null,
    /** The file picked for Restore (its name as the picker gave it), waiting for its password. */
    val picked: String? = null,
    val pickedUri: String? = null,
    /** The parts' files waiting for the next start. */
    val waiting: Int = 0,
    /** Z1: the key is being made (StrongBox's test can take a moment). */
    val making: Boolean = false,
    /** Z1's plain message (a key the phone refused, files that could not be rewritten now). */
    val msg: String? = null,
    /** W4's plain message (a wrong password, a damaged file, a file that could not be written). */
    val fileMsg: String? = null,
)

sealed interface SafeCmd {
    /** Delete all data removed filesDir/safe: drop the live state too. */
    data object Cleared : SafeCmd
    /** Z1 on or off (switching on makes the key, then encrypts what is kept; off decrypts it back). */
    data class Turn(val on: Boolean) : SafeCmd
    /** After a lost key: delete the files set aside and carry on with what the phone reads from now. */
    data object FreshStart : SafeCmd
    /** Z1: time the last 30 days' read again. */
    data object Measure : SafeCmd
    /** W4: write the backup file to [uri] (from the system Create document picker). The password is never kept. */
    class Make(val uri: String, val password: CharArray) : SafeCmd { override fun toString() = "Make(password not shown)" }
    /** W4: a file was picked for Restore (from the system Open document picker). */
    data class Pick(val uri: String) : SafeCmd
    class Restore(val uri: String, val password: CharArray) : SafeCmd { override fun toString() = "Restore(password not shown)" }
    /** Start Air Live again so the parts' waiting files are read in before anything loads. */
    data object Restart : SafeCmd
    /** Forget the last message and the picked file. */
    data object Dismiss : SafeCmd
}

object SafeText {
    /** The Z1 switch (Out's prefs). */
    const val KEY_ON = "z1.on"

    /** C-27: the switch stays off while the phone's key store did not answer at this start. */
    const val NOT_ANSWERING = "The phone's key store did not answer this time, so History encrypted cannot be switched on now: " +
        "a new key could leave files the older key encrypted unreadable. Air Live asks the key store again at its next start."

    /** One privacy paragraph. */
    const val PRIVACY = "History encrypted and the backup file (4.14, each off until you use it): with History encrypted on (Settings > " +
        "Privacy and licences), the files Air Live keeps (the history, recordings, day trails, notes, places, the weather and town " +
        "look-ups, phone counts and the other parts' own logs, also those written while the app is closed) are stored encrypted with " +
        "a key made inside this phone's secure hardware (the Android Keystore), which cannot be copied out of it. Left plain: settings " +
        "and switches, the secrets already sealed with their own key, the map pack and tiles, and copies made to leave the phone. A " +
        "small check file, the key's place and the restore notes " +
        "are kept in the app's private storage (filesDir/safe) until you switch it off or use Delete all history. A backup file is made only " +
        "when you tap Make a backup file, written where you pick in Android's file picker and locked with your password, which Air " +
        "Live never keeps (lost password = lost backup); it holds your history, recordings, trails and the parts' own logs, never the " +
        "Groq key, Google sign-in or any setting. Restore reads only the one file you pick. Nothing leaves the phone unless you move " +
        "the backup file yourself."

    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "History encrypted on this phone:" to "a switch that keeps the stored history encrypted with a key in the phone's secure hardware",
        "Backup file:" to "a password-protected file of your history that you keep, and reading it back in",
    )
    val NUMS: List<Num> = listOf(
        Num(
            "safeRead", Src.PHONE, listOf("The time this phone took to read the last 30 days"),
            "Not the time a screen takes to open: drawing, the sums and Health Connect's reads come on top, with Z1 on or off.",
            "One measurement on this phone at one moment: a busy or warm phone reads slower, and a second read comes from memory and is faster.",
        ),
    )

    val INFO = InfoText(
        "History encrypted on this phone: the files Air Live keeps (history, recordings, trails, notes, places, the parts' logs) are stored encrypted, with a key that never leaves the phone's secure hardware, so a copied file cannot be read.",
        "AES-256-GCM with a 256-bit key made inside the Android Keystore (StrongBox, the separate security chip, where the phone has one " +
            "and it is quick enough; else the trusted execution environment), marked not exportable. Each write is one sealed record: a " +
            "short mark, a new random 12-byte IV, the encrypted bytes and a 16-byte tag, so a changed byte is found and an append stays an " +
            "append. Switching on encrypts what is kept, one file at a time in the background (each file replaced whole, so a closed app " +
            "carries on where it stopped); switching off decrypts it back. A log that grows a line at a time is joined into 64 KB " +
            "records again every 16 lines. With the app closed, the receivers and jobs open the key before they write.",
        "This phone's Keystore and Air Live's own files.",
        "It protects copied files (a copy of the phone's storage, a repair shop). It does not hide anything from someone using the " +
            "unlocked phone: the app lock does that. If the key is ever lost, the files cannot be read by anyone: keep a backup file.",
    )

    val BACKUP_INFO = InfoText(
        "Backup file: one file with your history, locked with a password you choose, that you keep yourself and read back in on this phone or a new one.",
        "PBKDF2-HMAC-SHA256 with a random 16-byte salt and 310,000 rounds turns the password into a 256-bit key; AES-256-GCM seals a " +
            "zip of the history in 1 MB parts, each with its own tag and its place in the file. Restore reads the whole file first into " +
            "Air Live's private folder: a wrong password or a changed byte stops it there and nothing is added. Then it adds only what " +
            "this phone lacks: a day it already has keeps its own line, notes and recordings are joined by their time, so reading the same " +
            "file twice changes nothing.",
        "The history Air Live keeps on this phone (decrypted for the file when History encrypted is on).",
        "Lost password = lost backup: nobody can open the file without it, Air Live included. The Groq key, Google sign-in and every " +
            "setting stay out of it.",
    )

    val SPEED_INFO = InfoText(
        "The time this phone took to read the last 30 days of history files, with the part spent opening the encryption.",
        "Air Live reads each of the last 30 days' files (day lines, minutes, lanes, live heart seconds, live HRV, notes) three times " +
            "through the same code the screens use and keeps the middle time; then the same files three times as raw bytes. The " +
            "difference is the time spent opening the encryption.",
        "This phone's clock, right after the history was encrypted or when you tap Measure again.",
    )
}

object SafePart : OutPart {
    override fun init(app: Context) {
        SafeDroid.start(app)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Safe) SafeDroid.cmd(c.c)
    }
}

// ================================================================================================= Z1: the key and the records

/** The phone's key could not open an encrypted file (the key is gone, changed or not open yet). */
class SafeLocked(msg: String) : IOException(msg)

/** An AES-256-GCM key: the Android Keystore's or, in tests, one in memory; [where] names its place for the screen. */
class GcmKey(private val key: Key, val where: String) {
    /** Seals [plain] with a new random 12-byte IV that the cipher makes: (IV, ciphertext with its 16-byte tag). */
    fun seal(plain: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return c.iv to ct
    }

    fun open(iv: ByteArray, ct: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return c.doFinal(ct)
    }

    companion object {
        /** A key in memory (tests, and the timing in the report). */
        fun soft(raw: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }, where: String = "memory"): GcmKey = GcmKey(SecretKeySpec(raw, "AES"), where)
    }
}

/** The sealed record: mark (0xFF 'A' 'Z' '1'), version, IV (12), length (4), ciphertext + tag. Its plain body starts with a
 *  kind byte: [ADD] appends the rest at the end, [PATCH] writes it at the 4-byte offset that follows. */
object SafeRec {
    val MAGIC = byteArrayOf(0xFF.toByte(), 'A'.code.toByte(), 'Z'.code.toByte(), '1'.code.toByte())
    const val VERSION: Byte = 1
    const val HEAD = 4 + 1 + 12 + 4
    const val TAG = 16
    const val ADD: Byte = 0
    const val PATCH: Byte = 1
    /** The most plain bytes in one record of a whole-file write (a bad byte loses one part, not the file). */
    const val CHUNK = 65_536
    private val AAD = MAGIC + VERSION

    fun isSealed(b: ByteArray, n: Int = b.size): Boolean = n >= 4 && b[0] == MAGIC[0] && b[1] == MAGIC[1] && b[2] == MAGIC[2] && b[3] == MAGIC[3]

    fun record(key: GcmKey, body: ByteArray): ByteArray {
        val (iv, ct) = key.seal(body, AAD)
        require(iv.size == 12) { "a 12-byte IV" }
        return ByteBuffer.allocate(HEAD + ct.size).put(MAGIC).put(VERSION).put(iv).putInt(ct.size).put(ct).array()
    }

    /** [data] as [ADD] records of at most [CHUNK] bytes each (no data = one empty record, so the file still reads as sealed). */
    fun whole(key: GcmKey, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + (data.size / CHUNK + 1) * (HEAD + TAG + 1))
        var i = 0
        do {
            val n = minOf(CHUNK, data.size - i)
            val body = ByteArray(1 + n)
            body[0] = ADD
            System.arraycopy(data, i, body, 1, n)
            out.write(record(key, body))
            i += n
        } while (i < data.size)
        return out.toByteArray()
    }

    fun patch(key: GcmKey, off: Int, data: ByteArray): ByteArray =
        record(key, ByteBuffer.allocate(5 + data.size).put(PATCH).putInt(off).put(data).array())

    /** What a sealed file holds: the bytes, the records that opened and the ones that did not (changed or cut short). */
    class Opened(val data: ByteArray, val ok: Int, val bad: Int)

    private fun magicAt(b: ByteArray, p: Int) = p + 4 <= b.size && b[p] == MAGIC[0] && b[p + 1] == MAGIC[1] && b[p + 2] == MAGIC[2] && b[p + 3] == MAGIC[3]

    private fun nextMagic(b: ByteArray, from: Int): Int {
        var p = from
        while (p + 4 <= b.size) { if (magicAt(b, p)) return p; p++ }
        return -1
    }

    /** Opens every record of [b] in order; a record that does not open is skipped (the search goes on at the next mark). */
    fun open(key: GcmKey, b: ByteArray): Opened {
        var buf = ByteArray(maxOf(64, b.size))
        var len = 0
        fun room(n: Int) { if (n > buf.size) buf = buf.copyOf(maxOf(n, buf.size * 2)) }
        var ok = 0
        var bad = 0
        var p = if (magicAt(b, 0)) 0 else nextMagic(b, 0)
        while (p >= 0 && p < b.size) {
            if (p + HEAD + TAG > b.size) { bad++; break } // a cut-short tail
            val n = ByteBuffer.wrap(b, p + 17, 4).int
            val body = if (b[p + 4] != VERSION || n < TAG || p + HEAD + n > b.size) null else try {
                key.open(b.copyOfRange(p + 5, p + 17), b.copyOfRange(p + HEAD, p + HEAD + n), AAD)
            } catch (_: GeneralSecurityException) { null }
            if (body == null || body.isEmpty()) { bad++; p = nextMagic(b, p + 1); continue }
            when (body[0]) {
                ADD -> {
                    room(len + body.size - 1)
                    System.arraycopy(body, 1, buf, len, body.size - 1)
                    len += body.size - 1
                    ok++
                }
                PATCH -> {
                    val off = if (body.size >= 5) ByteBuffer.wrap(body, 1, 4).int else -1
                    if (off < 0) bad++ else {
                        val m = body.size - 5
                        room(off + m)
                        System.arraycopy(body, 5, buf, off, m)
                        len = maxOf(len, off + m)
                        ok++
                    }
                }
                else -> bad++
            }
            p += HEAD + n
        }
        return Opened(buf.copyOf(len), ok, bad)
    }
}

/**
 * The one read and write layer of the history stores. Plain files read and write as they always did; encrypted ones open
 * with [key]. Writes are encrypted while [encrypt] is on. One lock per file (striped), so the background rewrite and a store
 * never touch the same file at once. An encrypted file is never written over while the key is not open (a store that could
 * not read it would otherwise replace it with less).
 */
object SafeIo {
    @Volatile var key: GcmKey? = null
        private set
    @Volatile var encrypt: Boolean = false
        private set
    /** False until Z1's start decided about the key (SafeAndroid.kt); an encrypted file waits for it up to [WAIT_MS]. */
    @Volatile var ready: Boolean = false
        private set
    /** False once a scan found no encrypted file and no key: plain writes then skip the 4-byte look. */
    @Volatile var mayHaveSealed: Boolean = true
    /** Records skipped since the start because they did not open (a changed byte, a cut-short write). */
    @Volatile var damaged: Int = 0
    /**
     * 5.2 B8: a start is deciding about the key (SafeDroid.start, or SafeDroid.light in a process the app's screen never
     * opened: a receiver, a job, a service Android started again): until it has, every write waits for it (up to [WAIT_MS])
     * instead of writing plain while History encrypted is on.
     */
    @Volatile var starting: Boolean = false
        private set

    const val WAIT_MS = 5_000L

    /**
     * Critic C-27 failure 2: called (SafeDroid: at most once a minute, only while the key store did not answer at the start)
     * when a read or write found an encrypted file and no open key, so the key store is asked again and the data the stores
     * hold back in memory meanwhile (the live heart seconds and HRV) is written once it answers.
     */
    @Volatile var askAgain: (() -> Unit)? = null
    private val gate = Object()
    private val stripes = Array(64) { Any() }

    /** 5.2 B8: the key store's slow work kept off the screen's thread while History encrypted is on: [ioThread] writes the
     *  recording's streams in order, [joinThread] joins a log's small records into 64 KB ones. */
    private val ioThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "airlive-safe-io").apply { isDaemon = true } }
    private val joinThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "airlive-safe-join").apply { isDaemon = true } }
    private val joining: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 5.2 B8: a start began deciding about the key (writes wait for [setUp]). */
    fun begin() { if (!ready) starting = true }

    /** Z1's start (or a switch) decided: the key to use ([k], null = none) and whether new writes are encrypted. */
    fun setUp(k: GcmKey?, enc: Boolean) {
        key = k
        encrypt = enc && k != null
        if (encrypt) mayHaveSealed = true
        synchronized(gate) { ready = true; starting = false; gate.notifyAll() }
    }

    /** Tests: back to the state before Z1's start (plain, no key, not decided). */
    fun reset() {
        key = null; encrypt = false; ready = false; mayHaveSealed = true; damaged = 0; starting = false
    }

    /** A write over [f] waits for the start's decision: while one is running, or when [f] is encrypted and none has decided. */
    private fun mustWait(f: File): Boolean = !ready && (starting || (mayHaveSealed && f.exists() && sealed(f)))

    private fun lockOf(f: File): Any = stripes[(f.absolutePath.hashCode() and 0x7fffffff) % stripes.size]

    private fun waitReady() {
        if (ready) return
        synchronized(gate) {
            val end = System.currentTimeMillis() + WAIT_MS
            while (!ready) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                gate.wait(left)
            }
        }
    }

    /** True when [f] starts with the sealed record's mark. */
    fun sealed(f: File): Boolean = try {
        FileInputStream(f).use { s ->
            val h = ByteArray(4)
            var n = 0
            while (n < 4) { val r = s.read(h, n, 4 - n); if (r < 0) break; n += r }
            SafeRec.isSealed(h, n)
        }
    } catch (_: IOException) { false }

    private fun decode(f: File, b: ByteArray): ByteArray {
        val k = key ?: run { askAgain?.invoke(); throw SafeLocked("${f.name} is encrypted and this phone's key is not open") }
        val o = SafeRec.open(k, b)
        if (o.ok == 0 && o.bad > 0) throw SafeLocked("${f.name} does not open with this phone's key")
        if (o.bad > 0) damaged += o.bad
        return o.data
    }

    private fun readLocked(f: File): ByteArray? {
        if (!f.exists()) return null
        val b = f.readBytes()
        return if (SafeRec.isSealed(b)) decode(f, b) else b
    }

    /** The file's bytes as the store wrote them (opened when encrypted); null when there is no file. */
    fun read(f: File): ByteArray? {
        if (!ready && sealed(f)) waitReady()
        return synchronized(lockOf(f)) { readLocked(f) }
    }

    fun bytes(f: File): ByteArray = read(f) ?: throw java.io.FileNotFoundException(f.name)
    fun text(f: File): String? = read(f)?.toString(Charsets.UTF_8)
    /** The lines as File.readLines gives them (no empty last line after the final line break). */
    fun lines(f: File): List<String>? = text(f)?.let { StringReader(it).readLines() }
    /** For a reader that streams (the H12 export): plain files stream from disk, encrypted ones from their opened bytes. */
    fun input(f: File): InputStream = if (!sealed(f)) f.inputStream() else ByteArrayInputStream(bytes(f))

    /** The key a write over [f] uses: null = plain. Throws when [f] is encrypted and the key is not open. */
    private fun sealFor(f: File, isSealed: Boolean): GcmKey? {
        if (isSealed && key == null) { askAgain?.invoke(); throw SafeLocked("${f.name} is encrypted and this phone's key is not open: not written over") }
        return if (encrypt) key else null
    }

    private fun lookSealed(f: File): Boolean = (mayHaveSealed || encrypt) && f.exists() && sealed(f)

    private fun writeAtomicLocked(f: File, data: ByteArray, k: GcmKey?, tmp: File) {
        tmp.writeBytes(if (k == null) data else SafeRec.whole(k, data))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /** The whole file in place (what writeText / writeBytes did), encrypted while Z1 is on. */
    fun write(f: File, data: ByteArray) {
        if (mustWait(f)) waitReady()
        synchronized(lockOf(f)) {
            val s = lookSealed(f)
            val k = sealFor(f, s)
            f.writeBytes(if (k == null) data else SafeRec.whole(k, data))
        }
    }

    /** The whole file through a .tmp beside it and a rename (what the stores' tmp + rename did), encrypted while Z1 is on. */
    fun writeAtomic(f: File, data: ByteArray, tmp: File = File(f.path + ".tmp")) {
        if (mustWait(f)) waitReady()
        synchronized(lockOf(f)) {
            val s = lookSealed(f)
            writeAtomicLocked(f, data, sealFor(f, s), tmp)
        }
    }

    /** Adds [data] at the end: plain appends as before; encrypted adds one more record. A file in the other form is rewritten whole. */
    fun append(f: File, data: ByteArray) {
        if (mustWait(f)) waitReady()
        synchronized(lockOf(f)) {
            val exists = f.exists() && f.length() > 0
            val s = exists && lookSealed(f)
            val k = sealFor(f, s)
            when {
                k == null && !s -> FileOutputStream(f, true).use { it.write(data) }
                k != null && (s || !exists) -> {
                    FileOutputStream(f, true).use { it.write(SafeRec.whole(k, data)) }
                    // 5.2 B8: a log that grows a line at a time (a trail, a recording) is joined into 64 KB records again, in the
                    // background, once it holds more small ones than [joinAt] allows: a read opens a few records, not one a line
                    if (s && records(f) > joinAt(f.length())) joinLater(f)
                }
                else -> writeAtomicLocked(f, (readLocked(f) ?: ByteArray(0)) + data, k, File(f.path + ".tmp"))
            }
        }
    }

    /** 5.2 B8: the fewest small records an encrypted file may hold before [append] has them joined. */
    const val COMPACT_RECORDS = 16

    /** 5.2 B8: the records a file of [len] bytes may hold before it is joined: its 64 KB parts plus as many small ones again
     *  (at least [COMPACT_RECORDS]), so a join's cost comes to about one key store call an append. */
    fun joinAt(len: Long): Long {
        val parts = len / SafeRec.CHUNK + 1
        return parts + maxOf(COMPACT_RECORDS.toLong(), 2 * parts)
    }

    private fun joinLater(f: File) {
        if (!joining.add(f.path)) return
        joinThread.execute {
            // what was added while it ran may be past the limit again: one more join then
            var again = false
            try { again = join(f) && records(f) > joinAt(f.length()) } catch (_: Exception) {} finally { joining.remove(f.path) }
            if (again) joinLater(f)
        }
    }

    /** Deletes a cut-off rewrite's .z1tmp under its file's lock (a join may be writing it right now). */
    internal fun dropLeftover(t: File) {
        synchronized(lockOf(File(t.path.removeSuffix(".z1tmp")))) { t.delete() }
    }

    /**
     * 5.2 B8: joins [f]'s records into 64 KB ones. The slow part (opening and sealing again) runs outside the file's lock; under
     * it, what was added meanwhile goes on the end and the joined file replaces the old one through a .z1tmp. False when
     * nothing was joined: no key, a plain file, a record that does not open, or a file rewritten whole meanwhile (every whole
     * write starts with a new random IV, so its first bytes differ).
     */
    fun join(f: File): Boolean {
        val k = key ?: return false
        val snap = synchronized(lockOf(f)) { if (f.isFile) f.readBytes() else null } ?: return false
        if (!SafeRec.isSealed(snap)) return false
        val o = SafeRec.open(k, snap)
        if (o.bad > 0 || o.ok == 0) return false
        val whole = SafeRec.whole(k, o.data)
        return synchronized(lockOf(f)) {
            if (key !== k || !f.isFile || f.length() < snap.size) return@synchronized false
            val tail = RandomAccessFile(f, "r").use { r ->
                val head = ByteArray(minOf(snap.size, SafeRec.HEAD))
                r.readFully(head)
                if (!head.contentEquals(snap.copyOf(head.size))) return@synchronized false
                r.seek(snap.size.toLong())
                ByteArray((r.length() - snap.size).toInt()).also { r.readFully(it) }
            }
            val tmp = File(f.path + ".z1tmp")
            tmp.writeBytes(whole + tail)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            true
        }
    }

    /** Tests: waits until the joins and streams handed to SafeIo's threads so far are written ([ms] in all: thousands of
     *  queued appends take longer than a write's [WAIT_MS] on a busy test machine). */
    internal fun settle(ms: Long = 120_000L) {
        val end = System.currentTimeMillis() + ms
        fun left() = (end - System.currentTimeMillis()).coerceAtLeast(1L)
        do {
            ioThread.submit {}.get(left(), java.util.concurrent.TimeUnit.MILLISECONDS)
            joinThread.submit {}.get(left(), java.util.concurrent.TimeUnit.MILLISECONDS)
        } while (joining.isNotEmpty())
    }

    /** 5.2 B8: the sealed records in [f], counted from their heads (no key needed: each head says its length). */
    fun records(f: File): Int = try {
        RandomAccessFile(f, "r").use { r ->
            val len = r.length()
            val h = ByteArray(SafeRec.HEAD)
            var p = 0L
            var n = 0
            while (p + SafeRec.HEAD <= len) {
                r.seek(p)
                r.readFully(h)
                if (!SafeRec.isSealed(h)) break
                val m = ByteBuffer.wrap(h, 17, 4).int
                if (m < 0) break
                p += SafeRec.HEAD + m
                n++
            }
            n
        }
    } catch (_: IOException) { 0 }

    /**
     * 5.2 B8: a stream for a log written as it goes (a recording's heart rate log and route): what is written reaches [f] at
     * each flush, and every 8 KB, through [append]. With History encrypted off: plain bytes at the end at once, as before.
     * With it on: one sealed record a flush, written in order on SafeIo's own thread (the key store's work stays off the
     * screen's thread, which flushes every second while recording); close() waits for the last one. [fresh] starts [f] empty,
     * as FileOutputStream(f) did.
     */
    fun appender(f: File, fresh: Boolean = false): OutputStream {
        if (fresh) write(f, ByteArray(0))
        return object : OutputStream() {
            private val buf = ByteArrayOutputStream(8192)
            /** Once one flush went to [ioThread], every later one does (the lines stay in order). */
            private var queued: java.util.concurrent.Future<*>? = null
            override fun write(b: Int) { buf.write(b); if (buf.size() >= 8192) flush() }
            override fun write(b: ByteArray, off: Int, len: Int) { buf.write(b, off, len); if (buf.size() >= 8192) flush() }
            override fun flush() {
                if (buf.size() == 0) return
                val d = buf.toByteArray()
                buf.reset()
                if (encrypt || queued != null) queued = ioThread.submit { try { append(f, d) } catch (_: Exception) {} } else append(f, d)
            }
            override fun close() {
                flush()
                // the last line is on the phone before the caller goes on (it may read or delete the file next)
                try { queued?.get(WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
            }
        }
    }

    /** Writes [data] at byte [off] (the live heart seconds): plain in place as before; encrypted as one patch record (the file is
     *  rewritten whole from [full] when it is in the other form, or when its records have grown past the day plus [COMPACT]). */
    fun patch(f: File, off: Int, data: ByteArray, full: () -> ByteArray) {
        if (mustWait(f)) waitReady()
        synchronized(lockOf(f)) {
            val exists = f.exists()
            val s = exists && lookSealed(f)
            val k = sealFor(f, s)
            when {
                k == null && !s -> RandomAccessFile(f, "rw").use { r -> r.seek(off.toLong()); r.write(data) }
                k != null && (s || !exists) -> {
                    val all = full()
                    if (exists && f.length() > all.size + COMPACT) writeAtomicLocked(f, all, k, File(f.path + ".tmp"))
                    else FileOutputStream(f, true).use { it.write(SafeRec.patch(k, off, data)) }
                }
                else -> writeAtomicLocked(f, full(), k, File(f.path + ".tmp"))
            }
        }
    }

    const val COMPACT = 65_536

    /** Z1's background step for one file: rewritten whole, encrypted or plain as [seal] says, through a .z1tmp and a rename
     *  (a kill leaves the old file whole). True = rewritten. */
    fun convert(f: File, seal: Boolean): Boolean = synchronized(lockOf(f)) {
        if (!f.isFile) return@synchronized false
        if (sealed(f) == seal) return@synchronized false
        val data = readLocked(f) ?: return@synchronized false
        val k = if (seal) key ?: throw SafeLocked("no key to encrypt with") else null
        writeAtomicLocked(f, data, k, File(f.path + ".z1tmp"))
        true
    }

    /** Moves [f] to [to] under its lock (a lost key's files set aside). */
    fun move(f: File, to: File): Boolean = synchronized(lockOf(f)) {
        to.parentFile?.mkdirs()
        f.renameTo(to) || try { to.writeBytes(f.readBytes()); f.delete() } catch (_: IOException) { false }
    }
}

/*
 * 5.2 B8 (Z1 over every store): the File calls the stores made, through [SafeIo]. With History encrypted off each gives the
 * same bytes and the same results as the call it replaced (readText, readLines, readBytes, writeText, writeBytes, appendText;
 * a missing file still throws FileNotFoundException). Z1CoverageTest keeps the raw calls to the files that stay plain.
 */
fun File.zText(): String = SafeIo.text(this) ?: throw java.io.FileNotFoundException(path)
fun File.zLines(): List<String> = SafeIo.lines(this) ?: throw java.io.FileNotFoundException(path)
fun File.zBytes(): ByteArray = SafeIo.bytes(this)
fun File.zWrite(text: String) = SafeIo.write(this, text.toByteArray())
fun File.zWriteBytes(b: ByteArray) = SafeIo.write(this, b)
fun File.zAppend(text: String) = SafeIo.append(this, text.toByteArray())

// ================================================================================================= Z1: what is covered

object SafeInventory {
    /** The covered stores: id and the words for the screen (5.2 B8: every file Air Live keeps, apart from [NOT_COVERED]). */
    val GROUPS: List<Pair<String, String>> = listOf(
        "days" to "Day lines (one line a day)",
        "minutes" to "The band's minutes (heart rate and steps)",
        "lanes" to "Lanes kept per day (stages, calories by the hour, floors, workouts)",
        "liveheart" to "Live heart rate, a second at a time",
        "livehrv" to "Live HRV from the beat gaps",
        "notes" to "Notes on the heart graph",
        "rollups" to "Week, month and year sums for the long charts",
        "scores" to "The back-dated day scores and the history's own notes",
        "recordings" to "Recordings: their GPS points, heart rate logs, air pressure and list",
        "trails" to "Day trails (GPS, what you were doing, air pressure, stays)",
        "daynotes" to "Day notes",
        "places" to "Places you named, Wi-Fi places, rooms, the weather and town look-ups",
        "phone" to "Phone counts (steps, screen, calls, battery) and the recording check log",
        "parts" to "The other parts' own logs and notes (4.3 to 5.2)",
    )

    /** 5.2 B8: what History encrypted leaves plain, each with its reason (the files [PLAIN_DIRS] and [PLAIN_FILES] hold). */
    val NOT_COVERED: List<String> = listOf(
        "Settings and switches (Android keeps them for the app, outside its files)",
        "The AI key, the Google sign-in and the push password: each already encrypted with its own key in the phone's key store",
        "The offline map pack and the map tiles (public map data)",
        "Files you exported or shared yourself (copies made to leave the phone), and backup files (locked with their own password)",
        "History encrypted's own check file and notes",
    )

    /** Top folders of the app's folder that stay plain: Z1's own, share-sheet copies, exports, the map pack, sealed secrets. */
    val PLAIN_DIRS: Set<String> = setOf("safe", "share", "export", "mappack", "pushkey")

    /** Files that stay plain: secrets already sealed with their own Keystore key (KeystoreVault). */
    val PLAIN_FILES: Set<String> = setOf("ai/key.bin", "cloud/client-secret.bin", "cloud/token.bin")

    /** True for a file Z1 covers, by its path inside the app's folder (never a .tmp or .z1tmp left by a cut-off write). */
    fun covered(rel: String): Boolean {
        if (rel.isEmpty() || rel.endsWith(".tmp") || rel.endsWith(".z1tmp")) return false
        if (rel.substringAfterLast('/').startsWith(".")) return false
        if (rel.contains('/') && rel.substringBefore('/') in PLAIN_DIRS) return false
        return rel !in PLAIN_FILES
    }

    private val PLACES = setOf("places.csv", "wifi.csv", "wifilog.csv", "weather.csv", "towns.csv")
    private val PHONE = setOf("phonesteps.csv", "reclog.csv", "powerlog.csv", "doing.csv")

    /** The group of a covered file by its path inside the app's folder; null = not covered. */
    fun group(rel: String): String? = when {
        !covered(rel) -> null
        rel == "history/days.csv" -> "days"
        rel == "history/rollups.csv" -> "rollups"
        rel == "notes.csv" -> "notes"
        rel.startsWith("history/min/") && rel.endsWith(".bin") -> "minutes"
        rel.startsWith("history/lanes/") && rel.endsWith(".txt") -> "lanes"
        rel.startsWith("liveheart/") && rel.endsWith(".bin") -> "liveheart"
        rel.startsWith("livehrv/") && rel.endsWith(".txt") -> "livehrv"
        rel.startsWith("history/") -> "scores"
        rel.startsWith("tracks/") || rel.startsWith("rec/") -> "recordings"
        rel.startsWith("trails/") -> "trails"
        rel.startsWith("daynotes/") -> "daynotes"
        rel in PLACES || rel.startsWith("rooms/") -> "places"
        rel in PHONE || rel.startsWith("phone/") -> "phone"
        else -> "parts"
    }

    /** The history engine's stores (the 4.14 groups): what a backup file holds under their own names. */
    val HISTORY: Set<String> = setOf("days", "minutes", "lanes", "liveheart", "livehrv", "notes", "rollups")

    private val DAY_DIRS = listOf("history/min" to ".bin", "history/lanes" to ".txt", "liveheart" to ".bin", "livehrv" to ".txt")

    /** Every covered file under [root] (the app's folder), never a .tmp; the history engine's stores first, as before. */
    fun files(root: File): List<File> {
        val out = ArrayList<File>()
        val seen = HashSet<String>()
        fun add(f: File) { if (seen.add(f.path)) out += f }
        for (n in listOf("history/days.csv", "history/rollups.csv", "notes.csv")) File(root, n).takeIf { it.isFile }?.let(::add)
        for ((d, ext) in DAY_DIRS) File(root, d).listFiles()?.filter { it.isFile && it.name.endsWith(ext) }?.sortedBy { it.name }?.forEach(::add)
        // 5.2 B8: then every other file Air Live keeps, apart from the plain ones
        val top = root.listFiles()?.sortedBy { it.name }.orEmpty()
        for (t in top) {
            if (t.isDirectory && t.name in PLAIN_DIRS) continue
            val l = if (t.isFile) sequenceOf(t) else t.walkTopDown().filter { it.isFile }.sortedBy { it.path }
            for (f in l) if (covered(rel(root, f))) add(f)
        }
        return out
    }

    /** The covered files of the last [days] days up to [today] (each day's minutes, lanes, live seconds, live HRV) and the
     *  day lines and notes: what the 30-day read path opens. */
    fun lastDays(root: File, today: LocalDate, days: Int): List<File> {
        val out = ArrayList<File>()
        for (n in listOf("history/days.csv", "notes.csv")) File(root, n).takeIf { it.isFile }?.let { out += it }
        for (i in 0 until days) {
            val d = today.minusDays(i.toLong())
            for ((dir, ext) in DAY_DIRS) File(root, "$dir/$d$ext").takeIf { it.isFile }?.let { out += it }
        }
        return out
    }

    fun rel(root: File, f: File): String = f.relativeTo(root).path.replace('\\', '/')

    /** Each group's files, how many are encrypted and their bytes ([files] and [isSealed]: a scan the caller already made). */
    fun count(root: File, files: List<File> = files(root), isSealed: (File) -> Boolean = SafeIo::sealed): List<SafeGroup> {
        val by = files.groupBy { group(rel(root, it)) }
        return GROUPS.map { (id, name) ->
            val l = by[id].orEmpty()
            SafeGroup(id, name, l.size, l.count(isSealed), l.sumOf { it.length() })
        }
    }

    /** Leftovers of a rewrite cut off (.z1tmp) are deleted, in every folder Z1 covers (under the file's lock: SafeIo's
     *  background join may be writing one while the screen's start runs this). */
    fun clean(root: File) {
        root.walkTopDown().onEnter { it == root || !(it.parentFile == root && it.name in PLAIN_DIRS) }
            .filter { it.isFile && it.name.endsWith(".z1tmp") }.forEach { SafeIo.dropLeftover(it) }
    }
}

/** Z1's background rewrite and the decisions at start. */
object SafeMove {
    data class Step(val done: Int, val total: Int, val failed: Int)

    /** Rewrites every covered file under [root] not yet in the wanted form, one at a time; [go] false stops between files. */
    fun run(root: File, seal: Boolean, go: () -> Boolean = { true }, step: (Step) -> Unit = {}): Step {
        SafeInventory.clean(root)
        val todo = SafeInventory.files(root).filter { SafeIo.sealed(it) != seal }
        var done = 0
        var failed = 0
        step(Step(0, todo.size, 0))
        for (f in todo) {
            if (!go()) break
            try { SafeIo.convert(f, seal) } catch (_: Exception) { failed++ }
            done++
            if (done % 10 == 0 || done == todo.size) step(Step(done, todo.size, failed))
        }
        return Step(done, todo.size, failed)
    }

    /** A lost key: every covered file that is encrypted moves to [aside] (same paths inside), so the stores start empty and
     *  never write over them; (files, bytes) moved. */
    fun setAside(root: File, aside: File): Pair<Int, Long> {
        var n = 0
        var b = 0L
        for (f in SafeInventory.files(root)) if (SafeIo.sealed(f)) {
            val len = f.length()
            if (SafeIo.move(f, File(aside, SafeInventory.rel(root, f)))) { n++; b += len }
        }
        return n to b
    }

    /** What the phone's key store gave at start. */
    enum class KeyFound { OK, NONE, BROKEN, UNREACHABLE }

    /** The key store alias of the first key (4.14); each later key gets its own alias, "<ALIAS>.<ms made>". */
    const val ALIAS = "airlive.history.z1"

    /** An alias of Air Live's history keys. */
    fun ours(alias: String): Boolean = alias == ALIAS || alias.startsWith("$ALIAS.")

    /** When the key under [alias] was made (ms; the first key, [ALIAS] itself, reads 0): newer keys are tried first. */
    fun made(alias: String): Long = if (alias == ALIAS) 0L else alias.removePrefix("$ALIAS.").toLongOrNull() ?: 0L

    /**
     * Critic C-27 (round 2): a new key is always made under a new alias, never over an older key (which may still open
     * files): "<ALIAS>.<now>", one ms later while that name is taken.
     */
    fun newAlias(now: Long, taken: Collection<String>): String {
        var t = maxOf(now, 1L)
        while ("$ALIAS.$t" in taken) t++
        return "$ALIAS.$t"
    }

    /** How one key fits the history: it opens it, it does not, or nothing is encrypted yet (any key will do). */
    enum class KeyFit { OPENS, WRONG, FREE }

    /** The start's answer: what the key store gave, and the key to use with its alias (null unless [found] is OK). */
    data class Pick<K>(val found: KeyFound, val alias: String?, val key: K?)

    /**
     * Critic C-27 (round 2): the key store's answer at start, from every Air Live alias in [aliases], newest first.
     * - A key that opens the history wins; with nothing encrypted, the newest key that answered will do.
     * - [get] throwing or giving no key for an alias, or [fit] throwing (any error: a busy or failing key store), means the
     *   store did not answer for it. With encrypted files and no key that opens them, that is UNREACHABLE: tried again at the
     *   next start, never treated as a lost key.
     * - BROKEN only when every alias answered with a key and none opens the encrypted files.
     * Nothing here deletes a key.
     */
    fun <K : Any> choose(aliases: List<String>, get: (String) -> K?, fit: (K) -> KeyFit): Pick<K> {
        val mine = aliases.filter(::ours).sortedByDescending(::made)
        if (mine.isEmpty()) return Pick(KeyFound.NONE, null, null)
        var silent = false
        var free: Pick<K>? = null
        for (a in mine) {
            val k = try { get(a) } catch (_: Exception) { null }
            if (k == null) { silent = true; continue }
            when (try { fit(k) } catch (_: Exception) { null }) {
                KeyFit.OPENS -> return Pick(KeyFound.OK, a, k)
                KeyFit.FREE -> if (free == null) free = Pick(KeyFound.OK, a, k)
                KeyFit.WRONG -> {}
                null -> silent = true
            }
        }
        return free ?: Pick(if (silent) KeyFound.UNREACHABLE else KeyFound.BROKEN, null, null)
    }

    /** 5.2 B8: a process the screen never opened asks the key store only with the switch on or a check file kept (encrypted
     *  files may be there: half way through switching off); else it writes plain at once, as before. */
    fun lightAsks(want: Boolean, probe: Boolean): Boolean = want || probe

    /** Critic C-27: History encrypted may be switched on only once the key store has answered at this start. */
    fun mayTurnOn(found: KeyFound?): Boolean = found != null && found != KeyFound.UNREACHABLE

    /** What Z1 does at start: [want] = the switch, [key] = the key store's answer, [sealed] / [plain] = covered files in each form. */
    fun decide(want: Boolean, key: KeyFound, sealed: Int, plain: Int): Z1Phase = when (key) {
        KeyFound.OK -> if (want) (if (plain > 0) Z1Phase.ENCRYPTING else Z1Phase.ON) else (if (sealed > 0) Z1Phase.DECRYPTING else Z1Phase.OFF)
        KeyFound.NONE, KeyFound.BROKEN -> if (sealed > 0) Z1Phase.LOST else Z1Phase.OFF
        KeyFound.UNREACHABLE -> if (want) Z1Phase.ON else Z1Phase.OFF
    }

    /** StrongBox is used only when a 64 KB seal and open there takes at most this long (it serves every history read). */
    const val STRONGBOX_MAX_MS = 250L
    fun strongBoxQuick(ms: Long): Boolean = ms <= STRONGBOX_MAX_MS

    /** The words for where the key is. */
    fun whereWords(where: String?): String = when (where) {
        null -> "No key on this phone"
        "StrongBox" -> "StrongBox, the phone's separate security chip"
        "TEE" -> "The trusted execution environment (the phone's secure hardware)"
        "software" -> "Android's key store in software: this phone reports no secure hardware for it"
        else -> where
    }
}

/** Z1 on this phone: reading the last 30 days' files through [SafeIo] against reading their raw bytes. */
object SafeSpeedMath {
    fun measure(root: File, today: LocalDate, now: Long, days: Int = 30, clock: () -> Long = System::nanoTime): SafeSpeed? {
        val files = SafeInventory.lastDays(root, today, days)
        if (files.isEmpty()) return null
        fun once(read: (File) -> Unit): Double {
            val t0 = clock()
            for (f in files) try { read(f) } catch (_: Exception) {}
            return (clock() - t0) / 1e6
        }
        once { SafeIo.read(it) }
        val opened = listOf(once { SafeIo.read(it) }, once { SafeIo.read(it) }, once { SafeIo.read(it) }).sorted()[1]
        val raw = listOf(once { it.readBytes() }, once { it.readBytes() }, once { it.readBytes() }).sorted()[1]
        return SafeSpeed(days, files.size, files.sumOf { it.length() }, opened, (opened - raw).coerceAtLeast(0.0), now)
    }
}

/** The stores a restore adds through: the live ones this process holds (the engine's day archive and notes), found by path. */
object SafeLive {
    private val open = java.util.WeakHashMap<Any, String>()

    fun add(store: Any, at: File) { synchronized(open) { open[store] = at.absolutePath } }
    fun drop(store: Any) { synchronized(open) { open.remove(store) } }

    /** The live store of [kind] over [at], or null. */
    fun <T> find(at: File, kind: Class<T>): T? = synchronized(open) {
        open.entries.firstOrNull { kind.isInstance(it.key) && it.value == at.absolutePath }?.key?.let { kind.cast(it) }
    }
}

// ================================================================================================= W4: the container

class BackupError(val kind: Kind) : IOException(kind.words) {
    enum class Kind(val words: String) {
        NOT_OURS("This file is not an Air Live backup file. Nothing was added."),
        NEWER("This backup file was made by a newer Air Live. Update the app, then try again. Nothing was added."),
        PASSWORD("Wrong password, or the file is damaged at its start. Nothing was added."),
        DAMAGED("The file is damaged: it was cut short or changed after it was made. Nothing was added."),
        SHORT_PASSWORD("The password needs at least 8 characters."),
        TOO_BIG("A part of this file is larger than any Air Live writes. Nothing was added."),
    }
}

/**
 * The backup file: "ALBACKUP", version 1, PBKDF2 rounds (4 bytes), salt (16), base nonce (12), part size (4), then parts:
 * length (4) and AES-256-GCM ciphertext with its tag. Part i uses the base nonce with i mixed into its last 8 bytes, and the
 * header, i and whether it is the last part are bound into its tag: parts cannot be swapped, dropped or cut off unseen.
 */
object SafeFile {
    val MAGIC: ByteArray = "ALBACKUP".toByteArray(Charsets.US_ASCII)
    const val VERSION = 1
    /** OWASP's figure for PBKDF2-HMAC-SHA256 (2023): at least 310,000 rounds. */
    const val ROUNDS = 310_000
    const val MIN_PASSWORD = 8
    const val CHUNK = 1 shl 20
    const val HEAD = 8 + 1 + 4 + 16 + 12 + 4
    const val EXT = "albk"
    const val MIME = "application/octet-stream"
    private const val MAX_ROUNDS = 50_000_000

    /** PBKDF2 (RFC 8018) with HMAC-SHA256, written out so the bytes of the password are its UTF-8 on every phone. */
    fun pbkdf2(password: ByteArray, salt: ByteArray, rounds: Int, len: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        require(password.isNotEmpty()) { "a password" }
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val out = ByteArray(len)
        var block = 1
        var off = 0
        while (off < len) {
            mac.update(salt)
            mac.update(ByteBuffer.allocate(4).putInt(block).array())
            var u = mac.doFinal()
            val t = u.copyOf()
            for (r in 1 until rounds) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val n = minOf(t.size, len - off)
            System.arraycopy(t, 0, out, off, n)
            off += n
            block++
        }
        return out
    }

    fun utf8(p: CharArray): ByteArray {
        val bb = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(p))
        return ByteArray(bb.remaining()).also { bb.get(it) }
    }

    fun keyOf(password: CharArray, salt: ByteArray, rounds: Int): SecretKeySpec {
        val pw = utf8(password)
        try { return SecretKeySpec(pbkdf2(pw, salt, rounds, 32), "AES") } finally { pw.fill(0) }
    }

    fun header(rounds: Int, salt: ByteArray, nonce: ByteArray, chunk: Int): ByteArray =
        ByteBuffer.allocate(HEAD).put(MAGIC).put(VERSION.toByte()).putInt(rounds).put(salt).put(nonce).putInt(chunk).array()

    fun nonce(base: ByteArray, i: Long): ByteArray {
        val n = base.copyOf()
        for (k in 0 until 8) n[4 + k] = (n[4 + k].toInt() xor (i ushr (56 - 8 * k)).toInt()).toByte()
        return n
    }

    fun aad(header: ByteArray, i: Long, last: Boolean): ByteArray = header + ByteBuffer.allocate(9).putLong(i).put(if (last) 1.toByte() else 0.toByte()).array()

    private fun gcm(mode: Int, key: SecretKeySpec, nonce: ByteArray, aad: ByteArray, data: ByteArray, len: Int = data.size): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, key, GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(data, 0, len)
    }

    /** Seals what is written into parts; close() seals the last part (marked last) and closes [out]. */
    private class SealOut(private val out: OutputStream, private val key: SecretKeySpec, private val header: ByteArray, private val base: ByteArray, private val chunk: Int) : OutputStream() {
        private val buf = ByteArray(chunk)
        private var n = 0
        private var i = 0L
        private var closed = false

        init { out.write(header) }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var l = len
            while (l > 0) {
                if (n == chunk) emit(false)
                val m = minOf(l, chunk - n)
                System.arraycopy(b, o, buf, n, m)
                n += m; o += m; l -= m
            }
        }

        private fun emit(last: Boolean) {
            val ct = gcm(Cipher.ENCRYPT_MODE, key, nonce(base, i), aad(header, i, last), buf, n)
            out.write(ByteBuffer.allocate(4).putInt(ct.size).array())
            out.write(ct)
            i++
            n = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            out.flush()
            out.close()
        }
    }

    /** An output that seals everything written into [out] with a key from [password] ([rounds] of PBKDF2, a random salt). */
    fun sealer(out: OutputStream, password: CharArray, rounds: Int = ROUNDS, chunk: Int = CHUNK, random: SecureRandom = SecureRandom()): OutputStream {
        if (password.size < MIN_PASSWORD) throw BackupError(BackupError.Kind.SHORT_PASSWORD)
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val base = ByteArray(12).also { random.nextBytes(it) }
        return SealOut(out, keyOf(password, salt, rounds), header(rounds, salt, base, chunk), base, chunk)
    }

    private fun readN(i: InputStream, n: Int): ByteArray? {
        val b = ByteArray(n)
        var got = 0
        while (got < n) { val r = i.read(b, got, n - got); if (r < 0) return null; got += r }
        return b
    }

    private class OpenIn(src: InputStream, private val key: SecretKeySpec, private val header: ByteArray, private val base: ByteArray, private val chunk: Int) : InputStream() {
        private val inp = PushbackInputStream(src, 1)
        private var buf = ByteArray(0)
        private var pos = 0
        private var i = 0L
        private var done = false

        private fun next(): Boolean {
            if (done) return false
            val lb = readN(inp, 4) ?: throw BackupError(BackupError.Kind.DAMAGED) // the file must end with its last part
            val n = ByteBuffer.wrap(lb).int
            if (n < 16 || n > chunk + 16) throw BackupError(BackupError.Kind.DAMAGED)
            val ct = readN(inp, n) ?: throw BackupError(BackupError.Kind.DAMAGED)
            val b = inp.read()
            val last = b < 0
            if (!last) inp.unread(b)
            buf = try { gcm(Cipher.DECRYPT_MODE, key, nonce(base, i), aad(header, i, last), ct) } catch (_: GeneralSecurityException) {
                throw BackupError(if (i == 0L) BackupError.Kind.PASSWORD else BackupError.Kind.DAMAGED)
            }
            pos = 0
            i++
            if (last) done = true
            return true
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= buf.size) if (!next()) return -1
            val m = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, m)
            pos += m
            return m
        }
    }

    /** Reads [input]'s header and returns its opened content; throws [BackupError] (wrong password at the first part). */
    fun opener(input: InputStream, password: CharArray): InputStream {
        val h = readN(input, HEAD) ?: throw BackupError(BackupError.Kind.NOT_OURS)
        if (!h.copyOfRange(0, 8).contentEquals(MAGIC)) throw BackupError(BackupError.Kind.NOT_OURS)
        val b = ByteBuffer.wrap(h, 8, HEAD - 8)
        val version = b.get().toInt()
        if (version > VERSION) throw BackupError(BackupError.Kind.NEWER)
        if (version < 1) throw BackupError(BackupError.Kind.NOT_OURS)
        val rounds = b.int
        val salt = ByteArray(16).also { b.get(it) }
        val base = ByteArray(12).also { b.get(it) }
        val chunk = b.int
        if (rounds !in 1..MAX_ROUNDS || chunk !in 1..(16 shl 20)) throw BackupError(BackupError.Kind.DAMAGED)
        return OpenIn(input, keyOf(password, salt, rounds), h, base, chunk)
    }

    /** The rounds a file's header names (tests and the screen). */
    fun rounds(head: ByteArray): Int = ByteBuffer.wrap(head, 9, 4).int
}

/** Counts the bytes going through (the size of a backup file as it is written). */
private class CountingOut(out: OutputStream, private val tick: (Long) -> Unit) : FilterOutputStream(out) {
    var n = 0L
    private var told = 0L
    override fun write(b: Int) { out.write(b); n++; tell() }
    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); n += len; tell() }
    private fun tell() { if (n - told >= 256 * 1024) { told = n; tick(n) } }
}

private class CountingIn(private val src: InputStream, private val tick: (Long) -> Unit) : InputStream() {
    var n = 0L
    private var told = 0L
    override fun read(): Int = src.read().also { if (it >= 0) { n++; tell() } }
    override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len).also { if (it > 0) { n += it; tell() } }
    private fun tell() { if (n - told >= 256 * 1024) { told = n; tick(n) } }
    override fun close() = src.close()
}

// ================================================================================================= W4: what goes in, what comes back

object SafeBackup {
    const val README = "airlive-backup.txt"

    /** The parts' folders a restore can use (their files go back in at the app's next start, where the phone lacks them).
     *  Left out: the AI insights (the Groq key), the Google account, the map pack, the strap's pairing, the outside hub's last
     *  values, and the 4.14 parts (the request ledger, the push secret, the doors' allow list, the lock, the demo year). */
    val PARTS: List<String> = listOf(
        "sense", "games", "eve", "board", "plans", "guard", "rely", "tags", "trust", "exp", "read", "after", "scale", "food", "price",
        "cycles", "habits", "bedside", "pulse", "ways", "gauges", "checks", "effort", "records", "strength", "training", "measure",
        "outing", "views", "ranks", "burn", "phone",
        // 6.0 C-141: the day games' boards and bests, the captured hexes
        "daygames", "capture",
    )

    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")

    /** Every file a backup holds: (its name in the file, the file on this phone). */
    fun entries(root: File): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        fun rel(f: File) = SafeInventory.rel(root, f)
        // the history engine's stores (5.2 B8: Z1 now covers every store; the others follow under their own names below)
        for (f in SafeInventory.files(root)) if (SafeInventory.group(rel(f)) in SafeInventory.HISTORY && rel(f) != "history/rollups.csv") out += rel(f) to f
        File(root, "daynotes/notes.csv").takeIf { it.isFile }?.let { out += "daynotes/notes.csv" to it }
        // 6.0 C-141: heart tests (the real maximum, fitness and walk tests), recovery tests and named places, as Export everything has them
        for (n in SafeRestore.ROOT_LOGS) File(root, n).takeIf { it.isFile }?.let { out += n to it }
        // round 7 C-167: each recording's barometer (<start>.hpa) and each day's still fixes (<day>.stay) too
        File(root, "tracks").listFiles()?.filter { it.isFile && (it.name == "index.csv" || Regex("""\d+\.(csv|hpa)""").matches(it.name)) }?.sortedBy { it.name }
            ?.forEach { out += "tracks/${it.name}" to it }
        File(root, "trails").listFiles()?.filter { it.isFile && Regex("""\d{4}-\d{2}-\d{2}\.(csv|mode|hpa|stay)""").matches(it.name) }?.sortedBy { it.name }
            ?.forEach { out += "trails/${it.name}" to it }
        for (p in PARTS) {
            val d = File(root, p)
            if (!d.isDirectory) continue
            d.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                val r = rel(f)
                val name = f.name
                if (name.endsWith(".tmp") || name.endsWith(".z1tmp") || name.startsWith(".") || ExportPlan.secret(r)) return@forEach
                out += "parts/$r" to f
            }
        }
        return out
    }

    fun readme(now: Instant, zone: ZoneId, counts: Map<String, Int>): String = buildString {
        append("Air Live backup file, made ").append(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.UK).format(now.atZone(zone))).append(".\n")
        append("Locked with the password chosen then (PBKDF2-HMAC-SHA256, AES-256-GCM). Lost password = lost backup.\n")
        for ((k, v) in counts) append(k).append(": ").append(v).append('\n')
        append("Read it back in with Air Live: Settings > Band and data > Restore from a file. It adds only what that phone lacks.\n")
    }

    /** Writes the backup file of [root] into [out] (closed at the end). History files are read opened, so it works with Z1 on. */
    fun write(
        root: File, out: OutputStream, password: CharArray, now: Instant, zone: ZoneId,
        rounds: Int = SafeFile.ROUNDS, chunk: Int = SafeFile.CHUNK, progress: (Long) -> Unit = {},
    ): BackupMade {
        if (password.size < SafeFile.MIN_PASSWORD) throw BackupError(BackupError.Kind.SHORT_PASSWORD)
        val list = entries(root)
        val counts = linkedMapOf(
            "Day lines" to 0, "Days of band minutes" to list.count { it.first.startsWith("history/min/") },
            "Days of kept lanes" to list.count { it.first.startsWith("history/lanes/") },
            "Days of live heart seconds" to list.count { it.first.startsWith("liveheart/") },
            "Days of live HRV" to list.count { it.first.startsWith("livehrv/") },
            "Recordings" to list.count { it.first.startsWith("tracks/") && it.first.endsWith(".csv") && it.first != "tracks/index.csv" },
            "Trail files" to list.count { it.first.startsWith("trails/") },
            "Heart tests, recovery tests and places files" to list.count { it.first in SafeRestore.ROOT_LOGS },
            "Parts' files" to list.count { it.first.startsWith("parts/") },
        )
        val counting = CountingOut(out, progress)
        var files = 0
        // the day lines are read first: their count goes into the readme
        val dayBytes = list.firstOrNull { it.first == "history/days.csv" }?.let { (_, f) -> try { SafeIo.read(f) } catch (_: IOException) { null } }
        val days = dayBytes?.toString(Charsets.UTF_8)?.lineSequence()?.count { DayRec.parse(it) != null } ?: 0
        counts["Day lines"] = days
        ZipOutputStream(SafeFile.sealer(counting, password, rounds, chunk)).use { zip ->
            zip.putNextEntry(ZipEntry(README)); zip.write(readme(now, zone, counts).toByteArray()); zip.closeEntry()
            for ((name, f) in list) {
                val b = if (name == "history/days.csv") dayBytes else try { SafeIo.read(f) } catch (_: IOException) { null }
                if (b == null) continue
                zip.putNextEntry(ZipEntry(name)); zip.write(b); zip.closeEntry()
                files++
            }
        }
        return BackupMade(now.toEpochMilli(), counting.n, files, days)
    }

    /** The file name Create document suggests: airlive-backup-2026-12-11.albk. */
    fun name(now: Instant, zone: ZoneId): String = "airlive-backup-" + now.atZone(zone).toLocalDate() + "." + SafeFile.EXT
}

object SafeRestore {
    /** The largest file and the most bytes a backup can hold (a damaged or hostile zip stops there). */
    const val MAX_ENTRY = 64L shl 20
    const val MAX_TOTAL = 4L shl 30

    private val D = """\d{4}-\d{2}-\d{2}"""
    private val NAMES = listOf(
        Regex("history/days\\.csv"), Regex("notes\\.csv"), Regex("daynotes/notes\\.csv"), Regex("tracks/index\\.csv"),
        Regex("history/min/$D\\.bin"), Regex("history/lanes/$D\\.txt"), Regex("liveheart/$D\\.bin"), Regex("livehrv/$D\\.txt"),
        Regex("tracks/\\d+\\.(csv|hpa)"), Regex("trails/$D\\.(csv|mode|hpa|stay)"), // round 7 C-167: .hpa and .stay
        // 6.0 C-141
        Regex("lab\\.csv"), Regex("recovery\\.csv"), Regex("places\\.csv"),
    )
    private val SAFE_PATH = Regex("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*")

    /** True for a name a restore reads; anything else (a path outside the app's folders, a secret, an unknown file) is left out. */
    fun allowed(name: String): Boolean {
        if (name.contains("..") || name.startsWith("/") || name.contains('\\')) return false
        if (NAMES.any { it.matches(name) }) return true
        if (!name.startsWith("parts/")) return false
        val rest = name.removePrefix("parts/")
        val top = rest.substringBefore('/')
        return top in SafeBackup.PARTS && rest.contains('/') && SAFE_PATH.matches(rest) && !ExportPlan.secret(rest)
    }

    private fun readCapped(i: InputStream, max: Long): ByteArray? {
        val o = ByteArrayOutputStream()
        val b = ByteArray(16 * 1024)
        var n = 0L
        while (true) {
            val r = i.read(b)
            if (r < 0) break
            n += r
            if (n > max) return null
            o.write(b, 0, r)
        }
        return o.toByteArray()
    }

    /**
     * Reads the backup [input] with [password] whole into [stage] (history files through [SafeIo], so encrypted while Z1 is on;
     * the parts' files plain, as their folders keep them). Nothing outside [stage] is touched; on any error [stage] is deleted
     * and a [BackupError] says why. Returns the names left out.
     */
    fun stage(input: InputStream, password: CharArray, stage: File, progress: (Long) -> Unit = {}): Int {
        stage.deleteRecursively()
        stage.mkdirs()
        try {
            val opened = SafeFile.opener(CountingIn(input, progress), password)
            val zip = ZipInputStream(opened)
            var total = 0L
            var skipped = 0
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val b = readCapped(zip, MAX_ENTRY) ?: throw BackupError(BackupError.Kind.TOO_BIG)
                total += b.size
                if (total > MAX_TOTAL) throw BackupError(BackupError.Kind.TOO_BIG)
                if (e.name == SafeBackup.README) continue
                if (!allowed(e.name)) { skipped++; continue }
                val f = File(stage, e.name)
                f.parentFile?.mkdirs()
                if (e.name.startsWith("parts/")) f.writeBytes(b) else SafeIo.write(f, b)
            }
            // every part to the last, so a file cut after the zip's own end is still found
            val sink = ByteArray(16 * 1024)
            while (opened.read(sink) >= 0) {}
            return skipped
        } catch (e: BackupError) {
            stage.deleteRecursively(); throw e
        } catch (e: ZipException) {
            stage.deleteRecursively(); throw BackupError(BackupError.Kind.DAMAGED)
        } catch (e: IOException) {
            stage.deleteRecursively(); throw e
        } catch (e: RuntimeException) {
            stage.deleteRecursively(); throw BackupError(BackupError.Kind.DAMAGED)
        }
    }

    /** What the app's live parts need told after a merge (the day notes' state, the list of recordings), and "now". */
    class Hooks(val now: Long = System.currentTimeMillis(), val dayNotes: (List<DayNote>) -> Unit = {}, val sessions: (List<SessionMeta>) -> Unit = {})

    private fun date(s: String): LocalDate? = try { LocalDate.parse(s) } catch (_: Exception) { null }

    /** The days in [backup] that [phone] lacks (one per date, the first one in the file). */
    fun missingDays(phone: Set<LocalDate>, backup: List<DayRec>): List<DayRec> = backup.filter { it.date !in phone }.distinctBy { it.date }

    /** The items of [backup] whose key [phone] lacks (one per key). */
    fun <T, K> missing(phone: List<T>, backup: List<T>, key: (T) -> K): List<T> {
        val have = phone.map(key).toHashSet()
        return backup.filter { key(it) !in have }.distinctBy(key)
    }

    /** 6.0 C-141: the logs a backup holds under their own names: heart tests, recovery tests, named places. */
    val ROOT_LOGS = listOf("lab.csv", "recovery.csv", "places.csv")

    /** A line that starts with a time (10 digits = seconds, 13 = ms): what a log appends. */
    private val STAMPED = Regex("""\d{10,13}(,.*)?""")

    /** 6.0 C-141: [lines] of a joined log and how many came from the backup. */
    data class Joined(val lines: List<String>, val added: Int) {
        fun bytes(): ByteArray = lines.joinToString("") { it + "\n" }.toByteArray()
    }

    /**
     * 6.0 C-141: the phone's file [rel] with the lines of the backup's it lacks, or null when it is not a log that can be joined
     * that way (it stays as the phone has it, and is named). Heart tests join by (time, test), recovery tests by time, the parts'
     * logs by the whole line, all in time order; places by spot: a backup place is added where the phone has none within
     * [PlaceMath.R] and none of its kind (Home, Work), with the next free number.
     */
    /** A file's bytes already read through SafeIo, as lines (no file call here; a last newline adds no empty line). */
    private fun memLines(b: ByteArray): List<String> =
        b.toString(Charsets.UTF_8).lineSequence().toList().let { if (it.lastOrNull()?.isEmpty() == true) it.dropLast(1) else it }

    fun joinLines(rel: String, phone: List<String>, back: List<String>): Joined? {
        val p = phone.filter { it.isNotBlank() }
        val b = back.filter { it.isNotBlank() }
        if (rel == "places.csv") {
            val have = p.map { Place.parse(it) ?: return null }.toMutableList()
            val from = b.map { Place.parse(it) ?: return null }
            var id = have.maxOfOrNull { it.id } ?: 0
            val add = ArrayList<String>()
            for (x in from) {
                val clash = have.any { TrackMath.dist(it.lat, it.lon, x.lat, x.lon) <= PlaceMath.R || (x.kind != PlaceKind.OTHER && it.kind == x.kind) }
                if (clash) continue
                val n = x.copy(id = ++id)
                have += n; add += n.line()
            }
            return Joined(p + add, add.size)
        }
        if (!p.all { STAMPED.matches(it) } || !b.all { STAMPED.matches(it) }) return null
        val key: (String) -> String = when (rel) {
            "lab.csv" -> { l -> l.split(',').take(2).joinToString(",") }
            "recovery.csv" -> { l -> l.substringBefore(',') }
            else -> { l -> l }
        }
        val seen = p.map(key).toHashSet()
        val add = b.filter { seen.add(key(it)) }
        if (add.isEmpty()) return Joined(p, 0)
        return Joined((p + add).sortedBy { it.substringBefore(',').toLong() }, add.size)
    }

    /** 6.0 C-141: joins [back] (a file the restore read) into the phone's [t]: lines added, 0 when it had them all, null = not a log. */
    private fun joinInto(rel: String, t: File, back: File): Int? {
        val bb = try { SafeIo.read(back) } catch (_: Exception) { null } ?: return 0
        val pb = try { SafeIo.read(t) } catch (_: Exception) { return null } ?: ByteArray(0)
        if (pb.contentEquals(bb)) return 0
        if (bb.size > MAX_ENTRY) return null
        val j = joinLines(rel, memLines(pb), memLines(bb)) ?: return null
        if (j.added > 0) { t.parentFile?.mkdirs(); SafeIo.writeAtomic(t, j.bytes()) }
        return j.added
    }

    private fun appendLines(f: File, lines: List<String>) {
        if (lines.isEmpty()) return
        f.parentFile?.mkdirs()
        // 5.2 B8: through Z1 (the last byte is read opened: an encrypted file's last byte is its tag)
        val lead = if (f.isFile && f.length() > 0 && SafeIo.read(f)?.lastOrNull()?.let { it != '\n'.code.toByte() } == true) "\n" else ""
        SafeIo.append(f, (lead + lines.joinToString("") { l -> l + "\n" }).toByteArray())
    }

    /**
     * Adds what [stage] holds to the stores under [root], keeping everything this phone has: a day it has keeps its own line and
     * files, notes and day notes are joined by their time, recordings by their start; the parts' files this phone lacks wait in
     * filesDir/safe/restore/parts for the next start. [today]'s live seconds, live HRV and trail are left (the phone writes them
     * now). Then [stage] is deleted.
     */
    fun merge(root: File, stage: File, today: LocalDate, hooks: Hooks = Hooks(), skipped: Int = 0): Restored {
        var days = 0
        var kept = 0
        var dayFiles = 0
        var notes = 0
        var dayNotes = 0
        var recordings = 0
        var trails = 0
        var parts = 0
        var logLines = 0
        val keptFiles = ArrayList<String>()
        // day lines through the archive the app holds (or one opened for this)
        val histDir = File(root, "history")
        val live = SafeLive.find(histDir, Archive::class.java)
        val arch = live ?: Archive(histDir).also { SafeLive.drop(it) }
        SafeIo.lines(File(stage, "history/days.csv"))?.mapNotNull(DayRec::parse)?.let { recs ->
            val dates = recs.map { it.date }.toSet()
            days = arch.addMissing(recs)
            kept = dates.size - days
        }
        // per-day files: a day the phone has keeps its file
        for ((sub, ext, liveNow) in listOf(Triple("history/min", ".bin", false), Triple("history/lanes", ".txt", false), Triple("liveheart", ".bin", true), Triple("livehrv", ".txt", true))) {
            File(stage, sub).listFiles()?.sortedBy { it.name }?.forEach { f ->
                val d = date(f.name.removeSuffix(ext)) ?: return@forEach
                if (liveNow && !d.isBefore(today)) return@forEach
                val t = File(root, "$sub/${f.name}")
                if (t.exists() || (sub == "history/min" && arch.hasMinutes(d))) return@forEach
                val b = try { SafeIo.read(f) } catch (_: IOException) { null } ?: return@forEach
                t.parentFile?.mkdirs()
                SafeIo.writeAtomic(t, b)
                dayFiles++
            }
        }
        // notes on the heart graph, joined by their time
        SafeIo.lines(File(stage, "notes.csv"))?.mapNotNull(HrNote::parse)?.let { back ->
            val nf = File(root, "notes.csv")
            val store = SafeLive.find(nf, NoteStore::class.java) ?: NoteStore(nf).also { SafeLive.drop(it) }
            notes = store.addMissing(back)
        }
        // day notes, joined by day and time written
        SafeIo.text(File(stage, "daynotes/notes.csv"))?.let { t ->
            val f = File(root, "daynotes/notes.csv")
            val phone = try { if (f.isFile) DayNotes.parse(f.zText()) else emptyList() } catch (_: Exception) { emptyList() }
            val add = missing(phone, DayNotes.parse(t)) { it.date to it.at }
            if (add.isNotEmpty()) {
                val merged = (phone + add).sortedWith(DayNotes.ORDER)
                f.parentFile?.mkdirs()
                SafeIo.writeAtomic(f, DayNotes.text(merged).toByteArray()) // 5.2 B8: day notes through Z1
                dayNotes = add.size
                hooks.dayNotes(merged)
            }
        }
        // recordings, joined by their start; each one's points file added where the phone lacks it
        SafeIo.lines(File(stage, "tracks/index.csv"))?.mapNotNull(SessionMeta::parse)?.let { back ->
            val idx = File(root, "tracks/index.csv")
            val phone = try { if (idx.isFile) idx.zLines().mapNotNull(SessionMeta::parse) else emptyList() } catch (_: Exception) { emptyList() }
            val add = missing(phone, back) { it.start }
            for (m in add) {
                val src = File(stage, "tracks/${m.file}")
                val t = File(root, "tracks/${m.file}")
                if (src.isFile && !t.exists()) { t.parentFile?.mkdirs(); SafeIo.write(t, SafeIo.bytes(src)) }
            }
            appendLines(idx, add.map { it.line() })
            recordings = add.size
            if (add.isNotEmpty()) hooks.sessions(add)
            // round 7 C-167: each recording's barometer (the session's Climbed): copied where the phone lacks it, joined by
            // time where it has it, for every recording the phone now holds
            for (m in back.distinctBy { it.start }) {
                val s = File(stage, "tracks/${m.start}.hpa")
                if (!s.isFile || !File(root, "tracks/${m.file}").exists()) continue
                val t = File(root, "tracks/${m.start}.hpa")
                if (!t.exists()) { t.parentFile?.mkdirs(); SafeIo.write(t, SafeIo.bytes(s)) }
                else when (val j = joinInto("tracks/${m.start}.hpa", t, s)) { null -> keptFiles += "tracks/${m.start}.hpa"; else -> logLines += j }
            }
        }
        // day trails: a day the phone has no trail for gets the file's (its points, what you were doing, the air pressure).
        // Round 7 C-167: a day of still fixes alone (<day>.stay, a day in one place) comes back too, and a day the phone has
        // gets the still fixes and air pressure lines it lacks (joined by time); its own points stay as they are
        File(stage, "trails").listFiles()?.filter { it.name.endsWith(".csv") || it.name.endsWith(".stay") }?.map { it.name.substringBeforeLast('.') }
            ?.distinct()?.sorted()?.forEach { day ->
                val d = date(day) ?: return@forEach
                if (!d.isBefore(today)) return@forEach
                val hasPoints = File(root, "trails/$day.csv").exists()
                var added = false
                for (ext in listOf("csv", "mode", "hpa", "stay")) {
                    val s = File(stage, "trails/$day.$ext")
                    if (!s.isFile) continue
                    val t = File(root, "trails/$day.$ext")
                    val lines = ext == "hpa" || ext == "stay"
                    if (!t.exists()) {
                        if (hasPoints && !lines) continue
                        t.parentFile?.mkdirs(); SafeIo.write(t, SafeIo.bytes(s)); added = true
                    } else if (lines) {
                        when (val j = joinInto("trails/$day.$ext", t, s)) { null -> keptFiles += "trails/$day.$ext"; else -> if (j > 0) { logLines += j; added = true } }
                    }
                }
                if (added) trails++
            }
        // 6.0 C-141: heart tests, recovery tests and named places: joined with the phone's (a phone without them gets the file's)
        for (n in ROOT_LOGS) {
            val s = File(stage, n)
            if (!s.isFile) continue
            val t = File(root, n)
            if (!t.exists()) { SafeIo.write(t, SafeIo.bytes(s)); logLines += SafeIo.lines(t).orEmpty().count { it.isNotBlank() }; continue }
            when (val j = joinInto(n, t, s)) { null -> keptFiles += n; else -> logLines += j }
        }
        // the parts' files this phone lacks wait for the next start (their parts hold what they read in memory now); 6.0 C-141: a
        // log the phone has too gets the lines it lacks now, by time; any other file it has stays as it is and is named
        val sp = File(stage, "parts")
        if (sp.isDirectory) {
            val wait = waitDir(root)
            sp.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
                val rest = f.relativeTo(sp).path.replace('\\', '/')
                val w = File(wait, rest)
                if (w.exists()) return@forEach
                val t = File(root, rest)
                if (t.exists()) {
                    when (val j = joinInto(rest, t, f)) { null -> keptFiles += rest; else -> logLines += j }
                    return@forEach
                }
                w.parentFile?.mkdirs()
                if (!f.renameTo(w)) w.writeBytes(f.readBytes())
                parts++
            }
        }
        stage.deleteRecursively()
        return Restored(hooks.now, days, kept, dayFiles, notes, dayNotes, recordings, trails, parts, skipped, logLines, keptFiles)
    }

    fun waitDir(root: File) = File(root, "safe/restore/parts")

    /** The parts' files waiting for the next start. */
    fun waiting(root: File): Int = waitDir(root).takeIf { it.isDirectory }?.walkTopDown()?.count { it.isFile } ?: 0

    /** At the app's start, before the parts read their folders: each waiting file the phone still lacks goes in; the rest are
     *  dropped (the phone's file stays). The number added. */
    fun applyWaiting(root: File): Int {
        val w = waitDir(root)
        if (!w.isDirectory) return 0
        var n = 0
        w.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { f ->
            val rest = f.relativeTo(w).path.replace('\\', '/')
            val t = File(root, rest)
            if (!t.exists()) {
                t.parentFile?.mkdirs()
                if (!f.renameTo(t)) try { t.writeBytes(f.readBytes()) } catch (_: IOException) {}
                n++
            }
        }
        w.deleteRecursively()
        return n
    }
}
