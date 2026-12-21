package app.small.airlive

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Setup screen, a guide step and Settings > Permissions show. */
data class SetupUi(
    val snap: PermSnapshot = PermSnapshot(sdk = 26),
    val run: SetupRun = SetupRun(),
    /** The guide on screen: a flow step's, or one a card's "Turn on" opened (run idle). */
    val guide: Guide? = null,
    /** Back from Settings: true = granted (the Done tick, 800 ms), false = "Not on yet. Try again, or skip". */
    val back: Boolean? = null,
    val skipped: Set<Perm> = emptySet(),
    /** Setup was finished or skipped once: the app opens on Today. */
    val seen: Boolean = false,
) {
    val inFlow: Boolean get() = run.at != SetupStep.IDLE && run.at != SetupStep.DONE
}

sealed interface SetupCmd {
    /** "Allow all" (chosen = null), "Choose one by one" (the rows picked), or Settings' "Allow all that are off". */
    data class AllowAll(val chosen: Set<Perm>? = null) : SetupCmd
    /** The guide's main button: "Open settings" (or Open Play Store / Open App info). */
    data object Open : SetupCmd
    /** "Skip this" on a guide step. */
    data object Skip : SetupCmd
    /** "Start" on the Done screen or "Skip for now" on the overview. */
    data object Finish : SetupCmd
    /** A card's or a Settings row's "Turn on". */
    data class TurnOn(val perm: Perm) : SetupCmd
    /** Back out of a guide a "Turn on" opened. */
    data object CloseGuide : SetupCmd
}

/** 4.0: Usage access (also read by the phone pages). */
fun usageAccess(ctx: Context): Boolean = try {
    val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    @Suppress("DEPRECATION")
    val m = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    m == AppOpsManager.MODE_ALLOWED
} catch (_: Exception) { false }

/**
 * 4.0: reads the phone's permission state into a [PermSnapshot] (in onResume and after every answer) and runs the
 * Setup flow, its guide steps and each "Turn on" (the logic is in Setup.kt). Every permission request of the app passes
 * [noteAsk] / [noteHealthAsk] (MainActivity's two launchers), so asks are counted and a request that came back with no
 * dialog is noticed.
 */
class SetupCtl(private val app: Context, private val host: Engine, private val health: HealthReader, private val scope: CoroutineScope) {
    private val prefs = app.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private val pkg = app.packageName

    private var s: SetupUi
        get() = host.ui.setup
        set(v) = host.setSetup(v)

    private enum class Wait { NONE, DIALOGS, HEALTH, SMS, BACKGROUND, TURN_ON }

    private var wait = Wait.NONE
    private var askedAt = 0L
    private var asking: List<String> = emptyList()
    private var hcBefore: Set<String> = emptySet()
    private var hcAsking = false
    /** A Settings screen was opened for this guide: check it on return. */
    private var opened: Guide? = null
    private var tickJob: Job? = null

    fun load(): SetupUi = SetupUi(
        snap = quick(null),
        skipped = prefs.getStringSet("skipped", emptySet()).orEmpty().mapNotNull { n -> Perm.entries.firstOrNull { it.name == n } }.toSet(),
        seen = prefs.getBoolean("seen", false),
    )

    // ---------------------------------------------------------------- reading the phone

    private fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun perms(key: String) = prefs.getStringSet(key, emptySet()).orEmpty()

    /** Everything but Health Connect's grants (those need a suspend call); [prev] keeps the last Health Connect read. */
    private fun quick(prev: PermSnapshot?): PermSnapshot {
        val all = Perm.entries.flatMap { it.runtime }.distinct()
        val granted = all.filter(::has).toSet()
        val pm = app.packageManager
        PermSdk.now = Build.VERSION.SDK_INT // round 6 C-148: the Location row's words on Android 8 to 11
        return PermSnapshot(
            sdk = Build.VERSION.SDK_INT,
            granted = granted,
            asks = all.associateWith { prefs.getInt("ask:$it", 0) }.filterValues { it > 0 },
            rationale = all.filter { it !in granted && host.hostRationale(it) }.toSet(),
            noDialog = perms("noDialog") - granted,
            hc = prev?.hc ?: HcApp.AVAILABLE,
            hcWanted = prev?.hcWanted.orEmpty(),
            hcGranted = prev?.hcGranted.orEmpty(),
            // 6.0 C-68: a cold start knows nothing of Health Connect's grants until [refresh] reads them
            hcKnown = prev?.hcKnown ?: false,
            hcRefusals = prefs.getInt("hcRefusals", 0),
            usage = usageAccess(app),
            usageTries = prefs.getInt("usageTries", 0),
            battery = try { (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(pkg) } catch (_: Exception) { false },
            bgRestricted = Build.VERSION.SDK_INT >= 28 && try { (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isBackgroundRestricted } catch (_: Exception) { false },
            sideloaded = Build.VERSION.SDK_INT >= 33 && try {
                pm.getInstallSourceInfo(pkg).packageSource.let { it == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE || it == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE }
            } catch (_: Exception) { false },
            bgLabel = (if (Build.VERSION.SDK_INT >= 30) try { pm.backgroundPermissionOptionLabel.toString().takeIf { it.isNotBlank() } } catch (_: Exception) { null } else null)
                ?: "Allow all the time",
            restrictedDone = perms("restrictedDone").mapNotNull { n -> Perm.entries.firstOrNull { it.name == n } }.toSet(),
        )
    }

    /** The whole snapshot, Health Connect included, then [then] on the main thread. */
    fun refresh(then: (() -> Unit)? = null) {
        s = s.copy(snap = quick(s.snap))
        // never cancelled: a permission answer and onResume often arrive back to back and each has its own follow-up
        scope.launch {
            val hc = withContext(Dispatchers.IO) {
                try {
                    when (health.sdkStatus()) {
                        HealthConnectClient.SDK_AVAILABLE -> Triple(HcApp.AVAILABLE, health.setupPermissions(), health.granted())
                        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Triple(HcApp.UPDATE, emptySet(), emptySet())
                        else -> Triple(HcApp.MISSING, emptySet<String>(), emptySet<String>())
                    }
                } catch (_: Exception) { null }
            }
            hc?.let { (a, w, g) -> s = s.copy(snap = s.snap.copy(hc = a, hcWanted = w, hcGranted = g, hcKnown = true)) }
            then?.invoke()
        }
    }

    // ---------------------------------------------------------------- answers (MainActivity's launchers and onResume)

    /** Every runtime permission request of the app, just before it is launched. */
    fun noteAsk(perms: Array<String>) {
        val e = prefs.edit()
        perms.forEach { e.putInt("ask:$it", prefs.getInt("ask:$it", 0) + 1) }
        e.apply()
        asking = perms.toList()
        askedAt = SystemClock.elapsedRealtime()
    }

    fun noteHealthAsk() {
        hcBefore = s.snap.hcGranted
        hcAsking = true
    }

    /** The runtime permission dialogs answered (or came back at once). */
    fun onPerms() {
        val fast = SystemClock.elapsedRealtime() - askedAt < 300
        val notGranted = asking.filter { !has(it) }
        val nd = perms("noDialog").toMutableSet()
        if (fast) nd += notGranted else nd -= asking.toSet()
        nd -= asking.filter(::has).toSet()
        prefs.edit().putStringSet("noDialog", nd).apply()
        val w = wait
        wait = Wait.NONE
        refresh {
            when (w) {
                Wait.DIALOGS, Wait.SMS -> if (s.run.at == SetupStep.DIALOGS || s.run.at == SetupStep.SMS) advance()
                Wait.BACKGROUND -> checkGuide(fromSettings = false)
                // a card's Turn on came back with no dialog: Android will not ask again, so show the App info step
                Wait.TURN_ON -> if (fast && notGranted.isNotEmpty()) Perm.entries.firstOrNull { p -> p.runtime.any { it in notGranted } }?.let { show(GuideKind.APP_INFO, it) }
                else -> {}
            }
        }
    }

    /** Health Connect's sheet answered. */
    fun onHealth() {
        val asked = hcAsking
        hcAsking = false
        val w = wait
        wait = Wait.NONE
        refresh {
            if (asked && s.snap.hc == HcApp.AVAILABLE) {
                val now = s.snap.hcGranted
                val all = s.snap.hcWanted.isNotEmpty() && now.containsAll(s.snap.hcWanted)
                val n = if (all || !hcBefore.containsAll(now)) 0 else prefs.getInt("hcRefusals", 0) + 1
                prefs.edit().putInt("hcRefusals", n).apply()
                s = s.copy(snap = s.snap.copy(hcRefusals = n))
            }
            if (w == Wait.HEALTH && s.run.at == SetupStep.HEALTH) advance()
        }
    }

    /** The screen is back (from a Settings page too): read everything again and check an open guide. */
    fun onResume() {
        refresh { if (opened != null) checkGuide(fromSettings = true) }
    }

    // ---------------------------------------------------------------- commands

    fun cmd(c: SetupCmd) {
        when (c) {
            is SetupCmd.AllowAll -> refresh { s = s.copy(run = SetupFlow.start(s.snap, c.chosen), guide = null, back = null); runStep() }
            SetupCmd.Open -> open()
            SetupCmd.Skip -> {
                val p = s.guide?.perm
                if (p != null) {
                    val sk = s.skipped + p
                    prefs.edit().putStringSet("skipped", sk.map { it.name }.toSet()).apply()
                    s = s.copy(skipped = sk)
                }
                opened = null
                if (s.inFlow) advance() else s = s.copy(guide = null, back = null)
            }
            SetupCmd.Finish -> {
                prefs.edit().putBoolean("seen", true).apply()
                opened = null
                s = s.copy(seen = true, run = SetupRun(), guide = null, back = null)
            }
            is SetupCmd.TurnOn -> refresh { turnOn(c.perm) }
            SetupCmd.CloseGuide -> {
                opened = null
                if (!s.inFlow) s = s.copy(guide = null, back = null)
            }
        }
    }

    private fun turnOn(p: Perm) {
        when (val t = Guides.turnOn(p, s.snap)) {
            is TurnOn.Ask -> { wait = Wait.TURN_ON; host.hostAskPerms(t.perms.toTypedArray()) }
            TurnOn.HealthSheet -> if (s.snap.hcWanted.isNotEmpty()) host.hostAskHealth(s.snap.hcWanted)
            is TurnOn.Show -> show(t.kind, t.perm)
            TurnOn.None -> {}
        }
    }

    private fun show(kind: GuideKind, perm: Perm?) {
        s = s.copy(guide = Guides.guide(kind, s.snap, pkg, perm), back = null)
    }

    private fun advance() {
        tickJob?.cancel()
        opened = null
        s = s.copy(run = SetupFlow.advance(s.run, s.snap), guide = null, back = null)
        runStep()
    }

    /** Starts the step the flow is on: a request, a sheet or a guide on screen. */
    private fun runStep() {
        val r = s.run
        when (r.at) {
            SetupStep.DIALOGS -> {
                val list = PermLogic.dialogPerms(s.snap, r.chosen)
                if (list.isEmpty()) return advance()
                wait = Wait.DIALOGS
                host.hostAskPerms(list.toTypedArray())
            }
            SetupStep.HEALTH -> {
                if (s.snap.hcWanted.isEmpty()) return advance()
                wait = Wait.HEALTH
                host.hostAskHealth(s.snap.hcWanted)
            }
            SetupStep.SMS -> {
                wait = Wait.SMS
                host.hostAskPerms(arrayOf(Manifest.permission.SEND_SMS))
            }
            SetupStep.DONE, SetupStep.IDLE -> s = s.copy(guide = null, back = null)
            else -> Guides.forStep(r.at, r.retry)?.let { (k, p) -> show(k, p) }
        }
    }

    /** The guide's main button. */
    private fun open() {
        val g = s.guide ?: return
        // 6.0 C-142: Android 8's Health Connect step only explains (nothing to open): OK closes it
        if (g.kind == GuideKind.HC_APP && g.links.isEmpty()) { opened = null; if (s.inFlow) advance() else s = s.copy(guide = null, back = null); return }
        g.askFirst?.let {
            wait = Wait.BACKGROUND
            host.hostAskPerms(arrayOf(it))
            return
        }
        for (l in g.links) {
            val i = Intent(l.action)
            l.data?.let { i.data = Uri.parse(it) }
            l.pkg?.let { i.setPackage(it) }
            l.extras.forEach { (k, v) -> i.putExtra(k, v) }
            if (l.pkg == "com.android.vending") i.putExtra("overlay", true).putExtra("callerId", pkg)
            if (host.hostTryOpen(i)) {
                opened = g
                s = s.copy(back = null)
                return
            }
        }
        // nothing on this phone opens it: say so on the step (it stays skippable)
        s = s.copy(back = false)
    }

    /** Back on the guide: granted = the Done tick then the next step; else "Not on yet" (or E for a restricted setting). */
    private fun checkGuide(fromSettings: Boolean) {
        val g = s.guide ?: opened ?: return
        opened = null
        if (g.kind == GuideKind.RESTRICTED) {
            // E done: the blocked step runs again (a refusal after it counts as a plain refusal)
            val p = Guides.forStep(SetupStep.RESTRICTED, s.run.retry)?.second ?: g.perm
            p?.let { prefs.edit().putStringSet("restrictedDone", perms("restrictedDone") + it.name).apply() }
            s = s.copy(snap = quick(s.snap))
            if (s.inFlow) advance() else if (p != null) turnOn(p) else s = s.copy(guide = null)
            return
        }
        val p = g.perm ?: return
        val on = when (g.kind) {
            GuideKind.HC_APP -> s.snap.hc == HcApp.AVAILABLE
            else -> PermLogic.on(p, s.snap)
        }
        if (on) {
            s = s.copy(back = true)
            tickJob?.cancel()
            tickJob = scope.launch {
                delay(800)
                if (s.guide?.kind != g.kind) return@launch
                if (s.inFlow) advance()
                else if (g.kind == GuideKind.HC_APP && s.snap.hcWanted.isNotEmpty()) { s = s.copy(guide = null, back = null); host.hostAskHealth(s.snap.hcWanted) }
                else s = s.copy(guide = null, back = null)
            }
            return
        }
        if (fromSettings && g.kind == GuideKind.USAGE) {
            val n = prefs.getInt("usageTries", 0) + 1
            prefs.edit().putInt("usageTries", n).apply()
            s = s.copy(snap = s.snap.copy(usageTries = n))
            val r = SetupFlow.onReturn(s.run, s.snap)
            if (r != s.run) { s = s.copy(run = r); return runStep() }
            if (!s.inFlow && PermLogic.usageRestricted(s.snap)) return show(GuideKind.RESTRICTED, Perm.USAGE)
        }
        // the frames may change (background location refused twice: App info frames)
        s = s.copy(guide = Guides.guide(g.kind, s.snap, pkg, g.perm), back = false)
    }
}
