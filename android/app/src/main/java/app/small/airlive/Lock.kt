package app.small.airlive

import android.content.Context
import kotlin.math.max

/*
 * Air Live 4.14 fork E: Z2 app lock and hidden previews. Three settings in Out's prefs, all off until switched on:
 * "z2.lock" opens the app only after the phone's own lock (fingerprint, face, PIN, pattern or password: Android's
 * confirm-credential screen, no new permission), "z2.after" how long the app may be away before it locks again (at once,
 * 1 min, 5 min), "z2.hide" hides the app's contents in recent apps and blocks screenshots and screen recording of its pages
 * (FLAG_SECURE); "z2.shots" holds the end of an "Allow screenshots" window (10 minutes, then the block is back by itself).
 * Pure logic here (no android.* in the logic): the settings' rules and the lock's clock. LockAndroid.kt is the glue
 * (KeyguardManager, the window flags, MainActivity's start and stop). Nothing is kept in files: filesDir/lock stays empty.
 */

/** What this part draws (OutUi.lock): the phone's screen lock, the lock now and the last answer's line. */
data class LockUi(
    val ready: Boolean = false,
    /** The phone has a screen lock (PIN, pattern or password): null = not looked yet. */
    val secure: Boolean? = null,
    /** The app is locked now: MainActivity shows the cover instead of the app. */
    val locked: Boolean = false,
    /** The phone's lock screen is being asked now. */
    val asking: Boolean = false,
    /** The last answer when it was not a yes ("Not unlocked. Tap Unlock to try again."); null = nothing to say. */
    val note: String? = null,
)

/** Why the phone's own lock is asked. */
enum class LockAsk { UNLOCK, TURN_ON }

sealed interface LockCmd {
    /** Delete all data removed filesDir/lock: drop the live state too. */
    data object Cleared : LockCmd
    /** The switch: ask the phone's lock once, and turn the lock on only after a yes. */
    data object TurnOn : LockCmd
    /** The cover's Unlock. */
    data object Unlock : LockCmd
    /** Settings' Lock now. */
    data object LockNow : LockCmd
    /** "Allow screenshots" for [AppLock.SHOTS_MS] from [now] (off = the block back at once). */
    data class Shots(val on: Boolean, val now: Long) : LockCmd
    /** The glue: what the phone said ([ok]) to [why]; [noLock] = the phone has no screen lock any more. */
    data class Answer(val why: LockAsk, val ok: Boolean, val noLock: Boolean = false) : LockCmd
    /** The glue: whether the phone has a screen lock now. */
    data class Secure(val on: Boolean) : LockCmd
}

/** Z2's settings and their rules. */
object AppLock {
    const val ON = "z2.lock"
    const val AFTER = "z2.after"
    const val HIDE = "z2.hide"
    const val SHOTS = "z2.shots"

    /** "Lock again after": seconds away and their words. */
    val AFTERS = listOf(0, 60, 300)
    val AFTER_WORDS = listOf("At once", "1 min", "5 min")
    /** "Allow screenshots" lifts the block for this long, then it is back by itself. */
    const val SHOTS_MS = 10 * 60_000L
    /** A picker, a permission screen or the share sheet the app opens itself does not count as leaving unless it stays
     *  open this long (else "At once" would lock the app behind every picker). */
    const val HOP_MS = 5 * 60_000L

    const val NOT_UNLOCKED = "Not unlocked. Tap Unlock to try again."
    const val NOT_TURNED_ON = "Not turned on: the phone's lock was not confirmed."
    const val NO_LOCK = "This phone has no screen lock now, so the app lock is paused until one is set."

    /** The lock is on and can work (the phone has a screen lock, or has not been looked at yet). */
    fun on(o: OutUi): Boolean = o.on(ON) && o.lock.secure != false

    /** Seconds the app may be away before it locks again (one of [AFTERS]). */
    fun afterS(o: OutUi): Int = o.pref(AFTER)?.toIntOrNull()?.takeIf { it in AFTERS } ?: 0

    fun afterWords(o: OutUi): String = AFTER_WORDS[AFTERS.indexOf(afterS(o))]

    /** The end of the "Allow screenshots" window (epoch ms); null = not lifted. */
    fun shotsUntil(o: OutUi): Long? = o.pref(SHOTS)?.toLongOrNull()

    /** Screenshots are allowed now (the window is open). */
    fun shotsOpen(o: OutUi, now: Long): Boolean = shotsUntil(o)?.let { now < it } == true

    /** FLAG_SECURE on the app's windows now: Hide previews is on and the Allow screenshots window is not open. */
    fun secure(o: OutUi, now: Long): Boolean = o.on(HIDE) && !shotsOpen(o, now)

    /** Android 13+ can hide the recent-apps preview without blocking screenshots: with the lock on, or the block on. */
    fun hideRecents(o: OutUi, now: Long): Boolean = on(o) || secure(o, now)
}

/**
 * Z2 the lock's clock, pure: locked at start while the lock is on; after the app left the screen it locks again when it
 * comes back [AppLock.afterS] or more later ("At once" = any time away). A leave the app started itself (a picker, a
 * permission screen, the phone's lock screen) counts only after [AppLock.HOP_MS]; a screen it opened that never hid the
 * app (a see-through one) is forgotten when the app is back in front ([resumed]). Unlocking is the only way back.
 */
class LockClock(locked: Boolean = false) {
    var locked: Boolean = locked
        private set
    private var awayAt: Long? = null
    private var awayHop = false
    private var hop = false

    /** The process started: locked when the lock is on. */
    fun start(on: Boolean) { locked = on; awayAt = null; awayHop = false; hop = false }

    /** The app opened another screen itself (its own picker, a permission screen, the confirm screen). */
    fun hop() { hop = true }

    /** The app is in front again (after any [back]): a screen it opened that never hid it is forgotten. */
    fun resumed() { hop = false }

    /** The app left the screen at [now] (not a rotation): a leave through a screen it opened itself is a hop. */
    fun left(now: Long) {
        if (awayAt == null) { awayAt = now; awayHop = hop }
        hop = false
    }

    /** The app is back at [now]: locks when it was away long enough; returns the lock now. */
    fun back(now: Long, on: Boolean, afterMs: Long): Boolean {
        val t = awayAt
        val wasHop = awayHop
        awayAt = null
        awayHop = false
        if (!on) { locked = false; return false }
        if (t == null) return locked
        val away = now - t
        val limit = if (wasHop) max(afterMs, AppLock.HOP_MS) else afterMs
        if (away >= limit) locked = true
        return locked
    }

    fun unlocked() { locked = false; awayAt = null; awayHop = false; hop = false }

    fun lockNow() { locked = true }
}

object LockText {
    /** One privacy paragraph. */
    const val PRIVACY = "App lock and hidden previews (4.14): the switches (the lock, how soon it locks again, hide previews and " +
        "block screenshots, and the end of an Allow screenshots window) are kept in the app's private storage on this phone until you " +
        "change them or uninstall Air Live. The unlock is Android's own: your fingerprint, face, PIN, pattern or password is checked " +
        "by the phone and never reaches Air Live, which only hears yes or no. Nothing is kept in a file and nothing leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Air Live opens only after the phone's own lock" to "the app lock, hidden previews and the screenshot block (a feature, no number)",
    )
    val NUMS: List<Num> = emptyList()
}

object LockPart : OutPart {
    /** The lock's clock (one per process). */
    val clock = LockClock()

    /** The glue (LockAndroid.kt) asks the phone's lock screen. */
    @Volatile var ask: (LockAsk) -> Unit = {}

    override fun init(app: Context) {
        clock.start(Out.on(AppLock.ON))
        Out.set { it.copy(lock = it.lock.copy(ready = true, locked = clock.locked)) }
    }

    /** MainActivity left the screen (not a rotation). */
    fun left(now: Long) = clock.left(now)

    /** MainActivity is back: the lock now (the glue asks the phone's lock when true). */
    fun back(now: Long): Boolean {
        val o = Out.state
        val l = clock.back(now, AppLock.on(o), AppLock.afterS(o) * 1000L)
        if (o.lock.locked != l) Out.set { it.copy(lock = it.lock.copy(locked = l)) }
        return l
    }

    override fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Switch -> if (c.key == AppLock.ON && !c.on) { clock.unlocked(); Out.set { it.copy(lock = it.lock.copy(locked = false, note = null)) } }
            is OutCmd.Lock -> when (val l = c.c) {
                LockCmd.Cleared -> { clock.unlocked(); Out.set { it.copy(lock = LockUi(ready = true, secure = it.lock.secure)) } }
                LockCmd.TurnOn -> if (Out.state.lock.secure == false) Out.set { it.copy(lock = it.lock.copy(note = AppLock.NO_LOCK)) }
                    else { Out.set { it.copy(lock = it.lock.copy(asking = true, note = null)) }; ask(LockAsk.TURN_ON) }
                LockCmd.Unlock -> { Out.set { it.copy(lock = it.lock.copy(asking = true, note = null)) }; ask(LockAsk.UNLOCK) }
                LockCmd.LockNow -> if (AppLock.on(Out.state)) { clock.lockNow(); Out.set { it.copy(lock = it.lock.copy(locked = true, note = null)) } }
                is LockCmd.Shots -> Out.setPref(AppLock.SHOTS, if (l.on) (l.now + AppLock.SHOTS_MS).toString() else null)
                is LockCmd.Answer -> answer(l)
                is LockCmd.Secure -> if (Out.state.lock.secure != l.on) {
                    if (!l.on && clock.locked) clock.unlocked()
                    Out.set { it.copy(lock = it.lock.copy(secure = l.on, locked = clock.locked)) }
                }
            }
            else -> {}
        }
    }

    private fun answer(a: LockCmd.Answer) {
        when {
            a.noLock -> {
                // never lock anyone out: no screen lock = nothing to confirm with
                clock.unlocked()
                Out.set { it.copy(lock = it.lock.copy(secure = false, locked = false, asking = false, note = AppLock.NO_LOCK)) }
            }
            a.ok -> {
                if (a.why == LockAsk.TURN_ON) Out.setPref(AppLock.ON, "1")
                clock.unlocked()
                Out.set { it.copy(lock = it.lock.copy(secure = true, locked = false, asking = false, note = null)) }
            }
            else -> Out.set { it.copy(lock = it.lock.copy(asking = false, note = if (a.why == LockAsk.TURN_ON) AppLock.NOT_TURNED_ON else AppLock.NOT_UNLOCKED)) }
        }
    }
}
