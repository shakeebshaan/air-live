package app.small.airlive

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import java.lang.ref.WeakReference

/**
 * Air Live 4.14 Z2, the Android glue. The unlock is Android's own confirm-credential screen
 * (KeyguardManager.createConfirmDeviceCredentialIntent, API 21+, no permission): on Android 10+ it is the system's
 * biometric sheet with the PIN, pattern or password as the fallback (fingerprint or face where set up), on Android 8-9 the
 * phone's own PIN / pattern / password screen (with the fingerprint where the phone offers it there). The method is
 * deprecated since API 29 in favour of BiometricPrompt, which would need USE_BIOMETRIC; it still works through API 36, so
 * no new permission. It returns null when the phone has no screen lock: then the lock pauses itself and says why (never a
 * lock-out). Hidden previews and no screenshots: FLAG_SECURE on MainActivity's window (and the floating heart's) while
 * "z2.hide" is on and no Allow screenshots window is open; on Android 13+ setRecentsScreenshotEnabled(false) also hides the
 * recent-apps preview while the lock alone is on. MainActivity calls [attach], [started], [stopped], [resumed], [hop]
 * and [apply] (twice a second while on screen, so the end of an Allow screenshots window lands by itself).
 */
object LockGate {
    private var launch: ((Intent) -> Unit)? = null
    private var host: WeakReference<Activity>? = null
    private var pending: LockAsk? = null
    private var secureOn: Boolean? = null
    private var recentsOff: Boolean? = null

    /** MainActivity.onCreate: [start] launches the phone's confirm screen for a result (an ActivityResult launcher). */
    fun attach(a: Activity, start: (Intent) -> Unit) {
        host = WeakReference(a)
        launch = start
        secureOn = null
        recentsOff = null
        LockPart.ask = { why -> ask(why) }
        apply(a)
    }

    /** MainActivity.onDestroy. */
    fun detach(a: Activity) {
        if (host?.get() === a) { host = null; launch = null; pending = null }
    }

    private fun keyguard(ctx: Context): KeyguardManager? = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager

    /** The phone has a screen lock (PIN, pattern or password). */
    fun deviceSecure(ctx: Context): Boolean = try { keyguard(ctx)?.isDeviceSecure == true } catch (_: Exception) { false }

    @Suppress("DEPRECATION")
    private fun intent(ctx: Context, why: LockAsk): Intent? = try {
        keyguard(ctx)?.createConfirmDeviceCredentialIntent(
            if (why == LockAsk.TURN_ON) "Turn on the app lock" else "Unlock Air Live",
            if (why == LockAsk.TURN_ON) "Confirm it is you. Air Live will ask this each time it opens." else "Confirm it is you to open Air Live.",
        )
    } catch (_: Exception) { null }

    private fun ask(why: LockAsk) {
        val a = host?.get()
        val l = launch
        if (a == null || l == null) { Out.cmd(OutCmd.Lock(LockCmd.Answer(why, false))); return }
        val i = intent(a, why)
        if (i == null) { Out.cmd(OutCmd.Lock(LockCmd.Answer(why, false, noLock = !deviceSecure(a)))); return }
        pending = why
        try { l(i) } catch (_: Exception) { pending = null; Out.cmd(OutCmd.Lock(LockCmd.Answer(why, false))) }
    }

    /** The confirm screen's result (RESULT_OK = the phone said yes). */
    fun result(ok: Boolean) {
        val why = pending ?: LockAsk.UNLOCK
        pending = null
        Out.cmd(OutCmd.Lock(LockCmd.Answer(why, ok)))
    }

    /** MainActivity.onStart: note the phone's screen lock, lock when away long enough, and ask once for this lock. */
    fun started(a: Activity) {
        Out.cmd(OutCmd.Lock(LockCmd.Secure(deviceSecure(a))))
        val locked = LockPart.back(System.currentTimeMillis())
        if (locked && pending == null && !Out.state.lock.asking) Out.cmd(OutCmd.Lock(LockCmd.Unlock))
        apply(a)
    }

    /** MainActivity.onStop. */
    fun stopped(a: Activity) {
        if (!a.isChangingConfigurations) LockPart.left(System.currentTimeMillis())
    }

    /** MainActivity.onResume. */
    fun resumed() = LockPart.clock.resumed()

    /** MainActivity.startActivityForResult (every screen the app opens itself passes there). */
    fun hop() = LockPart.clock.hop()

    /** FLAG_SECURE and the recent-apps preview as the switches say now (cheap: changes the window only on a change). */
    fun apply(a: Activity) {
        val o = Out.state
        val now = System.currentTimeMillis()
        val sec = AppLock.secure(o, now)
        if (sec != secureOn) {
            secureOn = sec
            if (sec) a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val rec = AppLock.hideRecents(o, now)
        if (Build.VERSION.SDK_INT >= 33 && rec != recentsOff) {
            recentsOff = rec
            try { a.setRecentsScreenshotEnabled(!rec) } catch (_: Exception) {}
        }
    }

    /** Android's security settings, to set a screen lock. */
    fun openSecurity(ctx: Context) {
        try { ctx.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}
