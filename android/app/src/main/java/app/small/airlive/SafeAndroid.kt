package app.small.airlive

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * 4.14 fork A, the Android side of Z1 and W4: the key in the Android Keystore (AES-256-GCM, not exportable; StrongBox where the
 * phone has it and a 64 KB test there is quick enough, else the TEE), the decision at start (key there, gone or changed), the
 * background rewrite on one thread, and the backup file through the system Create document / Open document pickers (no
 * permission: the picker grants the one document). Files only under filesDir/safe: probe.bin (a sealed check line), key.txt
 * (where the key is and why), lost.txt, made.txt, restored.txt, speed.txt, unreadable/ (a lost key's files) and restore/.
 */
object SafeDroid {
    private const val PROBE = "Air Live history check"
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "airlive-safe").apply { isDaemon = true } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var app: Context? = null
    /** Each switch bumps it: a rewrite running for an older switch stops between files. */
    private val gen = AtomicInteger()
    /** C-27: the key store's answer at this start (null until [decide] ran); UNREACHABLE keeps the switch from turning on. */
    @Volatile private var found: SafeMove.KeyFound? = null

    private fun dir(a: Context) = File(a.filesDir, "safe")
    private fun f(a: Context, name: String) = File(dir(a), name)

    private fun put(file: File, text: String) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        } catch (_: Exception) {}
    }

    private fun get(file: File): String? = try { file.takeIf { it.isFile }?.readText() } catch (_: Exception) { null }

    private fun run(f: () -> Unit) = pool.execute { try { f() } catch (_: Throwable) {} }

    private fun ui(f: (SafeUi) -> SafeUi) = Out.set { it.copy(safe = f(it.safe)) }

    // ------------------------------------------------------------ start

    /** 5.2 B8: [light] ran in this process. */
    @Volatile private var lit = false

    /**
     * 5.2 B8: History encrypted in a process the app's screen never opened (a receiver, a job, a service Android started
     * again): AirApp calls this first thing in every process. The key is opened in the background (C-27's rules: no key is
     * made or deleted here) and every write waits for it ([SafeIo.begin]), so no store is written plain while the switch is
     * on. The full start ([start], from Out.ensure) still decides about a lost key and runs the rewrite.
     */
    fun light(a: Context) {
        if (lit) return
        lit = true
        SafeIo.begin()
        pool.execute {
            try {
                if (SafeIo.ready) return@execute
                val want = a.getSharedPreferences("outside", Context.MODE_PRIVATE).getString(SafeText.KEY_ON, null) == "1"
                // off, and no check file (nothing encrypted is kept): plain, without asking the key store
                if (!SafeMove.lightAsks(want, f(a, "probe.bin").isFile)) { SafeIo.setUp(null, false); return@execute }
                val (fd, key) = load(a, a.filesDir)
                if (!SafeIo.ready) SafeIo.setUp(if (fd == SafeMove.KeyFound.OK) key else null, want)
            } catch (_: Throwable) {
            } finally {
                if (!SafeIo.ready) SafeIo.setUp(null, false)
            }
        }
    }

    fun start(a: Context) {
        app = a
        SafeIo.askAgain = ::askAgain
        SafeIo.begin() // 5.2 B8: writes wait for the key's decision (below) instead of writing plain
        val root = a.filesDir
        // W4: the parts' files a restore left wait for this moment, before any part reads its folder (only with SafePart first
        // in Out.parts; otherwise they keep waiting rather than land under a part that already holds its state)
        val applied = if (Out.parts.firstOrNull() === SafePart) try { SafeRestore.applyWaiting(root) } catch (_: Exception) { 0 } else 0
        ui { it.copy(ready = true, fileMsg = if (applied > 0) "$applied files of the other parts came back from the backup file." else it.fileMsg) }
        run { decide(a) }
    }

    private fun lostWords(found: SafeMove.KeyFound): String = when (found) {
        SafeMove.KeyFound.NONE -> "The key in this phone's secure hardware is gone. Some phones drop app keys when the screen lock is reset or removed."
        else -> "The key in this phone's secure hardware no longer opens the files: it was replaced or made invalid, which a reset of the screen lock can do."
    }

    private fun decide(a: Context) {
        val root = a.filesDir
        val want = Out.on(SafeText.KEY_ON)
        // 5.2 B8: the key first, so the stores' first reads and writes wait for the key store only, not for the scan of every
        // file below (Z1 now covers every store)
        val probe = f(a, "probe.bin").isFile // before load(): it writes one for a key that opens the files
        val (found, key) = load(a, root)
        this.found = found
        if (found == SafeMove.KeyFound.OK) SafeIo.setUp(key, want)
        SafeInventory.clean(root)
        val files = SafeInventory.files(root)
        // switched off with no check file kept means nothing is encrypted (switching off deletes it only once every file is
        // plain): the files are counted, not opened
        val sealedSet = if (SafeMove.lightAsks(want, probe)) files.filterTo(HashSet()) { SafeIo.sealed(it) } else emptySet()
        val sealed = sealedSet.size
        val phase = SafeMove.decide(want, found, sealed, files.size - sealed)
        var msg: String? = null
        when (phase) {
            Z1Phase.LOST -> {
                // the files this phone cannot open move aside first, so no store reads them as empty and writes over them
                val (n, b) = SafeMove.setAside(root, f(a, "unreadable"))
                val lost = LostKey(lostWords(found), n, b, System.currentTimeMillis())
                put(f(a, "lost.txt"), lost.line())
                // C-27: the key stays in the key store (never deleted automatically): if it was a hiccup, it still opens them
                SafeIo.setUp(null, false)
                Out.setPref(SafeText.KEY_ON, null)
            }
            Z1Phase.OFF -> {
                // C-27: no key is deleted; an unused one stays in the key store, only its check file and note go
                if (key != null) { f(a, "probe.bin").delete(); f(a, "key.txt").delete() }
                SafeIo.setUp(null, false)
                SafeIo.mayHaveSealed = sealed > 0
                if (want) Out.setPref(SafeText.KEY_ON, null)
            }
            else -> {
                if (found == SafeMove.KeyFound.UNREACHABLE) {
                    SafeIo.setUp(null, false)
                    msg = NO_ANSWER
                } else SafeIo.setUp(key, want)
            }
        }
        val note = get(f(a, "key.txt"))?.split('|')
        ui {
            it.copy(
                ready = true, phase = phase, where = if (key != null && phase != Z1Phase.OFF) note?.getOrNull(0) ?: key.where else null,
                whereWhy = if (key != null && phase != Z1Phase.OFF) note?.getOrNull(1) else null, groups = if (phase == Z1Phase.LOST) SafeInventory.count(root) else SafeInventory.count(root, files) { f -> f in sealedSet },
                lost = get(f(a, "lost.txt"))?.let(LostKey::parse), speed = get(f(a, "speed.txt"))?.let(SafeSpeed::parse),
                made = get(f(a, "made.txt"))?.let(BackupMade::parse), restored = get(f(a, "restored.txt"))?.let(Restored::parse),
                waiting = SafeRestore.waiting(root), msg = msg ?: it.msg?.takeIf { m -> m != NO_ANSWER || found == SafeMove.KeyFound.UNREACHABLE },
            )
        }
        if (phase == Z1Phase.ENCRYPTING || phase == Z1Phase.DECRYPTING) job(a, phase == Z1Phase.ENCRYPTING, gen.get())
    }

    private const val NO_ANSWER = "The phone's key store did not answer this time: the encrypted history shows again once it answers (Air Live asks again each minute it is needed, and at every start)."
    private const val ASK_AGAIN_MS = 60_000L
    private val lastAsk = AtomicLong(0L)

    /**
     * Critic C-27 failure 2: the key store did not answer at the start, so the stores hold back what they could not write to
     * their encrypted files (the live heart seconds and HRV stay in memory). A refused read or write asks again here, at most
     * once a minute; once the key store answers, the start's decision runs again (any rewrite of the older run stops first)
     * and the held data is written at the stores' next flush.
     */
    private fun askAgain() {
        val a = app ?: return
        if (found != SafeMove.KeyFound.UNREACHABLE) return
        val now = System.currentTimeMillis()
        val last = lastAsk.get()
        if (now - last < ASK_AGAIN_MS || !lastAsk.compareAndSet(last, now)) return
        run {
            if (found != SafeMove.KeyFound.UNREACHABLE) return@run
            gen.incrementAndGet()
            decide(a)
        }
    }

    /**
     * The key store's answer and the key (its check file, or else one real encrypted file, must open with it). C-27 (critic
     * round 2): every Air Live alias is tried, newest first ([SafeMove.choose]); any key store error for a key, getKey's
     * UnrecoverableKeyException included, reads as UNREACHABLE (tried again at the next start), never as a lost key.
     */
    private fun load(a: Context, root: File): Pair<SafeMove.KeyFound, GcmKey?> {
        val ks = try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } } catch (_: Exception) { return SafeMove.KeyFound.UNREACHABLE to null }
        val names = try { ks.aliases().toList() } catch (_: Exception) { return SafeMove.KeyFound.UNREACHABLE to null }
        val p = f(a, "probe.bin")
        val sample by lazy { SafeInventory.files(root).firstOrNull { SafeIo.sealed(it) } } // only when the check file does not open
        fun probeOpens(g: GcmKey): Boolean = p.isFile && SafeRec.open(g, p.readBytes()).let { it.ok > 0 && it.data.toString(Charsets.UTF_8) == PROBE }
        val pick = SafeMove.choose(names, { n -> (ks.getKey(n, null) as? SecretKey)?.let { GcmKey(it, where(it)) } }) { g ->
            if (probeOpens(g)) SafeMove.KeyFit.OPENS
            else when (val s = sample) {
                null -> SafeMove.KeyFit.FREE
                else -> if (SafeRec.open(g, s.readBytes()).ok > 0) SafeMove.KeyFit.OPENS else SafeMove.KeyFit.WRONG
            }
        }
        val g = pick.key ?: return pick.found to null
        if (!(try { probeOpens(g) } catch (_: Exception) { false })) writeProbe(a, g)
        return SafeMove.KeyFound.OK to g
    }

    private fun writeProbe(a: Context, k: GcmKey) {
        try {
            dir(a).mkdirs()
            val tmp = f(a, "probe.bin.tmp")
            tmp.writeBytes(SafeRec.whole(k, PROBE.toByteArray()))
            val p = f(a, "probe.bin")
            if (!tmp.renameTo(p)) { p.delete(); tmp.renameTo(p) }
        } catch (_: Exception) {}
    }

    /** Where Android says the key is (API 31+ names StrongBox; before that only "secure hardware or not"). */
    private fun where(k: SecretKey): String = try {
        val info = SecretKeyFactory.getInstance(k.algorithm, "AndroidKeyStore").getKeySpec(k, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= 31) when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> "software"
            else -> "Secure hardware"
        } else {
            @Suppress("DEPRECATION")
            if (info.isInsideSecureHardware) "TEE" else "software"
        }
    } catch (_: Exception) { "Android Keystore" }

    private fun gen(alias: String, strong: Boolean): SecretKey {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (strong && Build.VERSION.SDK_INT >= 28) b.setIsStrongBoxBacked(true)
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(b.build())
        return g.generateKey()
    }

    /** A 64 KB seal and open with [k], in ms. */
    private fun roundTrip(k: GcmKey): Long {
        val data = ByteArray(65_536) { (it * 31).toByte() }
        val t0 = System.nanoTime()
        val (iv, ct) = k.seal(data, ByteArray(0))
        k.open(iv, ct, ByteArray(0))
        return (System.nanoTime() - t0) / 1_000_000
    }

    /**
     * Makes the key: StrongBox first where the phone has it and it is quick enough, else the TEE. (key, where, why).
     * C-27 (critic round 2): always under a new alias ([SafeMove.newAlias]); no older key is deleted or written over (it may
     * still open files). Only a key made here a moment ago and never used (a StrongBox key too slow or refused) is removed.
     */
    private fun makeKey(a: Context): Triple<GcmKey, String, String> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val taken = ks.aliases().toList()
        var why = "This phone has no StrongBox chip, so the key is in the TEE, apart from Android itself."
        var tried: String? = null
        if (Build.VERSION.SDK_INT >= 28 && a.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
            val sb = SafeMove.newAlias(System.currentTimeMillis(), taken)
            tried = sb
            try {
                val k = GcmKey(gen(sb, true), "StrongBox")
                val ms = roundTrip(k)
                if (SafeMove.strongBoxQuick(ms)) return Triple(k, "StrongBox", "A 64 KB test there took $ms ms.")
                ks.deleteEntry(sb)
                why = "This phone has StrongBox, but a 64 KB test there took $ms ms: too slow for every read, so the key is in the TEE."
            } catch (_: Exception) {
                try { if (ks.containsAlias(sb)) ks.deleteEntry(sb) } catch (_: Exception) {}
                why = "This phone's StrongBox did not take the key, so it is in the TEE."
            }
        }
        val sk = gen(SafeMove.newAlias(System.currentTimeMillis(), taken + listOfNotNull(tried)), false)
        val w = where(sk)
        if (w == "software") why = "This phone reports no secure hardware for app keys: the key is in Android's own key store, still never in a file."
        return Triple(GcmKey(sk, w), w, why)
    }

    // ------------------------------------------------------------ the switch and the rewrite

    private fun turn(on: Boolean) {
        val a = app ?: return
        val g = gen.incrementAndGet()
        if (on) {
            ui { it.copy(making = true, msg = null) }
            run {
                // C-27: with the key store not answering at this start, a new key could strand the files the old one sealed
                if (!SafeMove.mayTurnOn(found)) {
                    ui { it.copy(making = false, msg = SafeText.NOT_ANSWERING) }
                    return@run
                }
                try {
                    var k = SafeIo.key
                    if (k == null) {
                        val (nk, w, why) = makeKey(a)
                        writeProbe(a, nk)
                        put(f(a, "key.txt"), "$w|${why.replace('|', ' ')}")
                        ui { it.copy(where = w, whereWhy = why) }
                        k = nk
                    }
                    SafeIo.setUp(k, true)
                    Out.setPref(SafeText.KEY_ON, "1")
                    ui { it.copy(phase = Z1Phase.ENCRYPTING, making = false) }
                    job(a, true, g)
                } catch (e: Exception) {
                    ui { it.copy(making = false, phase = Z1Phase.OFF, msg = "This phone's key store refused to make a key (${e.javaClass.simpleName}). History encrypted stays off.") }
                }
            }
        } else {
            Out.setPref(SafeText.KEY_ON, null)
            SafeIo.setUp(SafeIo.key, false)
            ui { it.copy(phase = if (SafeIo.key != null) Z1Phase.DECRYPTING else Z1Phase.OFF, msg = null) }
            run { if (SafeIo.key != null) job(a, false, g) }
        }
    }

    private fun job(a: Context, seal: Boolean, g: Int) {
        val root = a.filesDir
        val st = SafeMove.run(root, seal, { gen.get() == g }) { s -> ui { it.copy(done = s.done, total = s.total) } }
        if (gen.get() != g) return
        val groups = SafeInventory.count(root)
        if (seal) {
            val speed = SafeSpeedMath.measure(root, LocalDate.now(), System.currentTimeMillis())
            speed?.let { put(f(a, "speed.txt"), it.line()) }
            ui {
                it.copy(
                    phase = Z1Phase.ON, done = 0, total = 0, groups = groups, speed = speed ?: it.speed,
                    msg = if (st.failed > 0) "${st.failed} files could not be encrypted now; they are tried again at the next start." else null,
                )
            }
        } else {
            val left = groups.sumOf { it.sealed }
            if (left == 0) {
                // C-27: the key stays in the key store (never deleted by the app); only its check file and notes go
                for (n in listOf("probe.bin", "key.txt", "speed.txt")) f(a, n).delete()
                SafeIo.setUp(null, false)
                SafeIo.mayHaveSealed = false
            }
            ui {
                it.copy(
                    phase = if (left == 0) Z1Phase.OFF else Z1Phase.DECRYPTING, done = 0, total = 0, groups = groups,
                    where = if (left == 0) null else it.where, whereWhy = if (left == 0) null else it.whereWhy, speed = if (left == 0) null else it.speed,
                    msg = if (left > 0) "$left files could not be decrypted now; they are tried again at the next start." else null,
                )
            }
        }
    }

    // ------------------------------------------------------------ W4

    private fun make(c: SafeCmd.Make) {
        val a = app ?: return
        ui { it.copy(busy = "Making the backup file", busyBytes = 0, fileMsg = null) }
        run {
            val uri = Uri.parse(c.uri)
            try {
                val out = (try { a.contentResolver.openOutputStream(uri, "wt") } catch (_: Exception) { null }
                    ?: a.contentResolver.openOutputStream(uri)) ?: throw IOException("no output")
                val m = out.use { SafeBackup.write(a.filesDir, it, c.password, Instant.now(), ZoneId.systemDefault()) { n -> ui { s -> s.copy(busyBytes = n) } } }
                put(f(a, "made.txt"), m.line())
                ui { it.copy(busy = null, made = m, fileMsg = null) }
            } catch (e: BackupError) {
                try { DocumentsContract.deleteDocument(a.contentResolver, uri) } catch (_: Exception) {}
                ui { it.copy(busy = null, fileMsg = e.kind.words) }
            } catch (e: Exception) {
                try { DocumentsContract.deleteDocument(a.contentResolver, uri) } catch (_: Exception) {}
                ui { it.copy(busy = null, fileMsg = "The backup file could not be written (${e.javaClass.simpleName}). Nothing was kept.") }
            } finally {
                c.password.fill('\u0000')
            }
        }
    }

    private fun pick(uri: String) {
        val a = app ?: return
        run {
            val name = try {
                a.contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null }
            ui { it.copy(picked = name ?: "The picked file", pickedUri = uri, fileMsg = null) }
        }
    }

    private fun restore(c: SafeCmd.Restore) {
        val a = app ?: return
        ui { it.copy(busy = "Reading the backup file", busyBytes = 0, fileMsg = null) }
        run {
            val root = a.filesDir
            val stage = f(a, "restore/new")
            try {
                val skipped = try {
                    a.contentResolver.openInputStream(Uri.parse(c.uri))?.use { SafeRestore.stage(it, c.password, stage) { n -> ui { s -> s.copy(busyBytes = n) } } }
                        ?: throw IOException("no input")
                } catch (e: BackupError) {
                    ui { it.copy(busy = null, fileMsg = e.kind.words) }; return@run
                } catch (e: Exception) {
                    stage.deleteRecursively()
                    ui { it.copy(busy = null, fileMsg = "The file could not be read (${e.javaClass.simpleName}). Nothing was added.") }; return@run
                }
                ui { it.copy(busy = "Adding what this phone lacks") }
                val hooks = SafeRestore.Hooks(
                    System.currentTimeMillis(),
                    dayNotes = { l -> Out.set { o -> o.copy(dayNotes = o.dayNotes.copy(notes = l)) } },
                    sessions = { m -> main.post { try { Engine.peek()?.addSessions(m) } catch (_: Exception) {} } },
                )
                val r = try { SafeRestore.merge(root, stage, LocalDate.now(), hooks, skipped) } catch (e: Exception) {
                    stage.deleteRecursively()
                    ui { it.copy(busy = null, fileMsg = "Stopped part way (${e.javaClass.simpleName}): what was added stays, and reading the same file again adds the rest.") }
                    return@run
                }
                put(f(a, "restored.txt"), r.line())
                // the history's sums and scores take the added days; the insights are worked out again
                main.post { try { Engine.peek()?.hist?.afterArchive() } catch (_: Exception) {}; try { Out.again() } catch (_: Exception) {} }
                ui { it.copy(busy = null, restored = r, picked = null, pickedUri = null, waiting = SafeRestore.waiting(root), groups = SafeInventory.count(root), fileMsg = null) }
            } finally {
                c.password.fill('\u0000')
            }
        }
    }

    /** Android's App info for Air Live (Force stop there, then open Air Live: the parts' waiting files go in at that start). */
    private fun appInfo() {
        val a = app ?: return
        try {
            a.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    private fun fresh() {
        val a = app ?: return
        run {
            f(a, "unreadable").deleteRecursively()
            f(a, "lost.txt").delete()
            ui { it.copy(lost = null, groups = SafeInventory.count(a.filesDir), msg = null) }
        }
    }

    private fun measure() {
        val a = app ?: return
        run {
            val sp = SafeSpeedMath.measure(a.filesDir, LocalDate.now(), System.currentTimeMillis())
            sp?.let { put(f(a, "speed.txt"), it.line()) }
            ui { it.copy(speed = sp ?: it.speed, msg = if (sp == null) "No history files from the last 30 days to read yet." else null) }
        }
    }

    /** Delete all data removed filesDir/safe: the live state goes; with Z1 on, its check file and key note are written again. */
    private fun cleared() {
        val a = app ?: return
        val now = Out.state.safe
        ui { SafeUi(ready = true, phase = now.phase, where = now.where, whereWhy = now.whereWhy) }
        run {
            SafeIo.key?.let { k ->
                writeProbe(a, k)
                now.where?.let { w -> put(f(a, "key.txt"), "$w|${(now.whereWhy ?: "").replace('|', ' ')}") }
            }
            ui { it.copy(groups = SafeInventory.count(a.filesDir)) }
        }
    }

    fun cmd(c: SafeCmd) {
        when (c) {
            SafeCmd.Cleared -> cleared()
            is SafeCmd.Turn -> turn(c.on)
            SafeCmd.FreshStart -> fresh()
            SafeCmd.Measure -> measure()
            is SafeCmd.Make -> make(c)
            is SafeCmd.Pick -> pick(c.uri)
            is SafeCmd.Restore -> restore(c)
            SafeCmd.Restart -> appInfo()
            SafeCmd.Dismiss -> ui { it.copy(fileMsg = null, picked = null, pickedUri = null) }
        }
    }
}
