package app.small.airlive

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.Executors

/*
 * Air Live 4.14 fork D, the Android side of the doors (Doors.kt has the rules): Z9's provider, Z10's trampoline, Z12's
 * receiver, and the glue that keeps their logs (filesDir/doors, one background thread), the numbers for the door and the
 * components switched on or off with their switches.
 */

/** Z9: the read-only door. Query only; the group's permission (manifest path-permission AND checked here) plus the allow list. */
class DoorsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val c = context ?: return null
        val now = System.currentTimeMillis()
        val app = caller(c)
        val path = DoorContract.path(uri.path)
        val p = c.getSharedPreferences(DoorsDroid.PREFS, Context.MODE_PRIVATE)
        val has = path != null && c.checkCallingPermission(path.group.perm) == PackageManager.PERMISSION_GRANTED
        val why = DoorRules.read(p.getString(DoorKeys.Z9, null) == "1", app, path, has, DoorRules.allowSet(p.getString(DoorKeys.Z9_ALLOW, null)))
        if (why != null || path == null) {
            DoorsDroid.log(c, Door.READ, DoorLog(now, app.orEmpty(), path?.group?.id ?: uri.path.orEmpty().take(40), false, why ?: DoorRules.NO_PATH))
            return path?.let { MatrixCursor(it.names) }
        }
        val rows = DoorsDroid.readSnap(c)?.rows(path).orEmpty()
        val cur = MatrixCursor(path.names)
        for (r in rows) cur.addRow(r.toTypedArray())
        DoorsDroid.log(c, Door.READ, DoorLog(now, app.orEmpty(), path.group.id, true,
            if (rows.isEmpty()) "0 rows: nothing worked out yet" else "${rows.size} row" + (if (rows.size == 1) "" else "s") + " from ${path.path}"))
        return cur
    }

    /** The calling app's package, as Android names it. */
    private fun caller(c: Context): String? = try {
        callingPackage ?: c.packageManager.getPackagesForUid(Binder.getCallingUid())?.firstOrNull()
    } catch (_: Exception) { null }

    override fun getType(uri: Uri): String? = DoorContract.path(uri.path)?.let { "vnd.android.cursor.dir/vnd.${DoorKeys.AUTHORITY}.${it.path.replace('/', '.')}" }

    private fun refuse(what: String): Nothing {
        context?.let { c -> DoorsDroid.log(c, Door.READ, DoorLog(System.currentTimeMillis(), caller(c).orEmpty(), what, false, "Refused: the door is read-only")) }
        throw SecurityException("Air Live's door is read-only")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = refuse("write")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = refuse("write")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = refuse("write")
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = refuse("file")
}

/** Z12: other apps ask for one wrist buzz (an explicit broadcast to this package, behind [DoorKeys.BUZZ_PERM]). */
class BuzzInbox : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != DoorKeys.BUZZ_ACTION) return
        val a = c.applicationContext ?: c
        val from = DoorsDroid.sender(this, i)
        val pending = goAsync()
        DoorsDroid.buzzAsk(a, from, BuzzInboxRules.cleanWhy(i.getStringExtra(DoorKeys.EXTRA_WHY))) { try { pending.finish() } catch (_: Exception) {} }
    }
}

/** Z10: an automation app's command. A see-through screen for a moment (so Android lets the recording start), then gone. */
class AutoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { DoorsDroid.auto(this, intent, DoorsDroid.referrerOf(this)) } catch (_: Exception) {}
        finish()
    }
}

/** The doors' glue: logs, the numbers for the door, the components, the band buzz requests. */
object DoorsDroid {
    /** The hub's preferences (Out keeps every 4.3+ switch there). */
    const val PREFS = "outside"
    /** The buzz receiver's async result ends after this; a buzz that runs longer is still logged when it ends. */
    private const val HOLD_MS = 25_000L
    private const val FOLLOW_MAX_MS = 60_000L

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "doors").apply { isDaemon = true } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var app: Context? = null
    /** The last band buzz asked for through the inbox or the coach (epoch ms). */
    @Volatile private var lastBandAt: Long? = null

    fun dir(c: Context) = File(c.filesDir, "doors")
    private fun file(c: Context, d: Door) = File(dir(c), d.file)
    private fun snapFile(c: Context) = File(dir(c), "numbers.tsv")
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun on(c: Context, key: String) = prefs(c).getString(key, null) == "1"

    fun init(a: Context) {
        app = a
        DoorsPart.coachHook = { coachBuzz() }
        io.execute { try { load(a); syncNow(a) } catch (_: Exception) {} }
    }

    // ------------------------------------------------------------ the logs

    /** Appends a line to [d]'s log (any thread) and shows it. */
    fun log(c: Context, d: Door, e: DoorLog) {
        val a = c.applicationContext ?: c
        io.execute {
            try {
                val f = file(a, d)
                f.parentFile?.mkdirs()
                f.zAppend(e.line() + "\n")
                trim(f)
            } catch (_: Exception) {}
            Out.set { it.copy(doors = it.doors.add(d, e)) }
            labels(a, listOf(e.app))
        }
    }

    /** A log past [DoorLogs.TRIM_AT] lines keeps its newest [DoorLogs.KEEP] (written whole, then renamed). */
    private fun trim(f: File) {
        if (f.length() < DoorLogs.TRIM_AT * 40L) return
        val lines = f.zLines()
        if (lines.size <= DoorLogs.TRIM_AT) return
        val tmp = File(f.path + ".tmp")
        SafeIo.writeAtomic(f, (lines.takeLast(DoorLogs.KEEP).joinToString("") { it + "\n" }).toByteArray(), tmp)
    }

    /** Read the logs and the app names again (a door screen opened). */
    fun reload() { app?.let { a -> io.execute { try { load(a) } catch (_: Exception) {} } } }

    private fun load(a: Context) {
        fun read(d: Door) = try { file(a, d).takeIf { it.exists() }?.zText()?.let { DoorLogs.shown(DoorLogs.parse(it)) } } catch (_: Exception) { null }.orEmpty()
        val r = read(Door.READ)
        val au = read(Door.AUTO)
        val b = read(Door.BUZZ)
        val at = snapFile(a).takeIf { it.exists() }?.lastModified()
        Out.set { it.copy(doors = it.doors.copy(reads = r, autos = au, buzzes = b, numbersAt = at)) }
        val p = prefs(a)
        val pk = (r + au + b).map { it.app } + DoorRules.allowSet(p.getString(DoorKeys.Z9_ALLOW, null)).map { it.substringBefore('|') } +
            DoorRules.allowSet(p.getString(DoorKeys.Z12_ALLOW, null))
        labels(a, pk.distinct())
    }

    /** App names for packages this phone lets Air Live see (an app that used a door is visible to it). */
    private fun labels(a: Context, pkgs: Collection<String>) {
        val have = Out.state.doors.labels
        val add = pkgs.filter { it !in have && DoorRules.isPkg(it) }.mapNotNull { p ->
            try { p to a.packageManager.getApplicationLabel(a.packageManager.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { null }
        }
        if (add.isNotEmpty()) Out.set { it.copy(doors = it.doors.copy(labels = it.doors.labels + add)) }
    }

    // ------------------------------------------------------------ Z9 the numbers for the door

    /** Written whole, then renamed (a reader never sees half a file). */
    fun writeSnap(s: DoorSnap) {
        val a = app ?: return
        io.execute {
            try {
                if (!on(a, DoorKeys.Z9)) return@execute
                val f = snapFile(a)
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                SafeIo.writeAtomic(f, (s.text()).toByteArray(), tmp)
                Out.set { it.copy(doors = it.doors.copy(numbersAt = s.at)) }
            } catch (_: Exception) {}
        }
    }

    fun readSnap(c: Context): DoorSnap? = try { snapFile(c).takeIf { it.exists() }?.zText()?.let { DoorSnap.parse(it) } } catch (_: Exception) { null }

    // ------------------------------------------------------------ the components follow their switches

    fun sync() { app?.let { a -> io.execute { try { syncNow(a) } catch (_: Exception) {} } } }

    private fun syncNow(a: Context) {
        set(a, DoorsProvider::class.java, on(a, DoorKeys.Z9))
        set(a, AutoActivity::class.java, on(a, DoorKeys.Z10))
        set(a, BuzzInbox::class.java, on(a, DoorKeys.Z12))
        // the door closed: its copy of the numbers goes
        if (!on(a, DoorKeys.Z9)) { snapFile(a).delete(); Out.set { it.copy(doors = it.doors.copy(numbersAt = null)) } }
    }

    private fun set(a: Context, cls: Class<*>, enabled: Boolean) {
        val pm = a.packageManager
        val cn = ComponentName(a, cls)
        val want = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        try {
            val now = pm.getComponentEnabledSetting(cn)
            // the manifest says disabled, so "default" counts as disabled
            val isOn = now == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            if (isOn != enabled) pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------ Z10

    /** The app that started AutoActivity, as far as Android says (Android 14+: only when that app shares it; else the referrer it gives). */
    fun referrerOf(act: Activity): String? = try {
        val shared = if (Build.VERSION.SDK_INT >= 34) act.launchedFromPackage else null
        shared ?: act.referrer?.takeIf { it.scheme == "android-app" }?.host
    } catch (_: Exception) { null }

    fun auto(act: Activity, i: Intent?, from: String?) {
        val a = act.applicationContext ?: act
        Out.ensure(a)
        val cmd = AutoCmd.of(i?.action)
        val e = Engine.get(a)
        val lab = e.ui.lab
        val tag = AutoRules.cleanTag(i?.getStringExtra(DoorKeys.EXTRA_TAG)) ?: lab.prefs[SessionTest.PREF_TAG]?.let { AutoRules.cleanTag(it) }
        // C-6 / C-24: nothing runs while the app is locked or in demo mode (logged and said, like a refusal)
        val held = AutoRules.held(Demo.active, Out.state.lock.locked)
        val plan = if (held != null) AutoRules.Plan(AutoRules.Act.NONE, false, held, tag.orEmpty())
            else AutoRules.plan(cmd, Out.on(DoorKeys.Z10), e.ui.recording, lab.running, lab.run?.kind, tag)
        when (plan.act) {
            // the same calls as the H17 shortcuts and the I5 tags (OutSurf.kt Surfaces.open, OutData.kt DataOut.open)
            AutoRules.Act.START_RECORD -> e.toggleRecord()
            AutoRules.Act.STOP_RECORD -> e.stopRecord()
            AutoRules.Act.START_SESSION -> e.lab(LabCmd.Start("session", plan.tag))
            AutoRules.Act.STOP_SESSION -> e.lab(LabCmd.Stop)
            AutoRules.Act.NONE -> {}
        }
        log(a, Door.AUTO, DoorLog(System.currentTimeMillis(), from?.takeIf { DoorRules.isPkg(it) }.orEmpty(), cmd?.words ?: (i?.action ?: "no action").take(60), plan.ok, plan.words))
        if (plan.act != AutoRules.Act.NONE || !plan.ok) SurfAndroid.toast(a, "Air Live: " + plan.words)
    }

    // ------------------------------------------------------------ Z12

    /** Who sent a buzz request: Android 14+ names a sender that shares its identity; else the maker of the PendingIntent it attached. */
    fun sender(r: BroadcastReceiver, i: Intent): String? {
        try { if (Build.VERSION.SDK_INT >= 34) r.sentFromPackage?.let { return it } } catch (_: Exception) {}
        return try {
            val pi: PendingIntent? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(DoorKeys.EXTRA_APP, PendingIntent::class.java)
            else @Suppress("DEPRECATION") (i.getParcelableExtra(DoorKeys.EXTRA_APP) as? PendingIntent)
            pi?.creatorPackage
        } catch (_: Exception) { null }
    }

    private fun proven(a: Context, b: BuzzUi): Boolean = prefs(a).getString(DoorKeys.Z12_PROVEN, null) != null || BuzzInboxRules.proven(b)

    /** An app's request: checked against the switch, L2's check, the permission and the allow list, then one band buzz through L2. */
    fun buzzAsk(a: Context, app: String?, why: String?, done: () -> Unit) {
        main.post {
            var finished = false
            val end = { if (!finished) { finished = true; done() } }
            try {
                Out.ensure(a)
                val p = prefs(a)
                val b = BandBuzzer.state(a)
                val has = app != null && DoorRules.isPkg(app) && try { a.packageManager.checkPermission(DoorKeys.BUZZ_PERM, app) == PackageManager.PERMISSION_GRANTED } catch (_: Exception) { false }
                val now = System.currentTimeMillis()
                val no = BuzzInboxRules.decide(on(a, DoorKeys.Z12), BuzzInboxRules.gate(b, proven(a, b)), app, false, has,
                    DoorRules.allowSet(p.getString(DoorKeys.Z12_ALLOW, null)), BandBuzzer.busy, lastBandAt, now)
                val what = why ?: "a buzz"
                if (no != null) { log(a, Door.BUZZ, DoorLog(now, app.orEmpty(), what, false, no)); end(); return@post }
                band(a, app.orEmpty(), what, now, end)
            } catch (_: Exception) { end() }
        }
    }

    /** The breathing coach's band beat (CoachPacer): no app, no allow list; the same switch check, L2 check and spacing. */
    private fun coachBuzz() {
        val a = app ?: return
        main.post {
            try {
                val b = BandBuzzer.state(a)
                val now = System.currentTimeMillis()
                val no = BuzzInboxRules.decide(on(a, DoorKeys.Z12_COACH), BuzzInboxRules.gate(b, proven(a, b)), null, true, true, emptySet(), BandBuzzer.busy, lastBandAt, now)
                if (no != null) { log(a, Door.BUZZ, DoorLog(now, DoorLogs.COACH, "breath in", false, no)); return@post }
                band(a, DoorLogs.COACH, "breath in", now) {}
            } catch (_: Exception) {}
        }
    }

    /** One band buzz through L2 (BandBuzzer keeps its own rules too); the outcome is logged when the try ends. */
    private fun band(a: Context, who: String, what: String, now: Long, end: () -> Unit) {
        lastBandAt = now
        val started = try { BandBuzzer.buzz(a) } catch (_: Exception) { false }
        if (!started) {
            log(a, Door.BUZZ, DoorLog(now, who, what, false, "Not buzzed: the band buzz did not start (busy, or within 20 s of its last buzz)"))
            end(); return
        }
        main.postDelayed({ end() }, HOLD_MS)
        val t0 = System.currentTimeMillis()
        val follow = object : Runnable {
            override fun run() {
                if (BandBuzzer.busy && System.currentTimeMillis() - t0 < FOLLOW_MAX_MS) { main.postDelayed(this, 500); return }
                val st = BandBuzzer.state(a)
                val ok = !BandBuzzer.busy && st.lastAt >= now && st.lastOk == true && st.last == BuzzOutcome.DONE.words
                val words = when {
                    BandBuzzer.busy -> "Still trying after a minute"
                    st.lastAt >= now -> st.last ?: "No answer"
                    else -> "No answer"
                }
                log(a, Door.BUZZ, DoorLog(now, who, what, ok, words))
                end()
            }
        }
        main.postDelayed(follow, 500)
    }
}
