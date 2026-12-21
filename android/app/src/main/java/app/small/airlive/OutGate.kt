package app.small.airlive

import android.content.Context
import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Critic C-6 (round 1): who may run an outside action (Record, Session, Breathe, Mark, Bedtime, Workout, Focus ...).
 * The app's own doors carry a per-install token ([EXTRA_TOKEN]): the quick tile, the launcher shortcuts (published as
 * dynamic shortcuts, so no other app can read their intent), an NFC tag read through Android's NFC dispatch. Anything
 * else (another app sending the action) runs it only while "Commands from automation apps" (Z10) is on and the app is
 * not locked; otherwise the app just opens. Demo mode runs no action at all (critic C-24). Opening a screen is never an
 * action, so it is always allowed.
 */
object OutGate {
    const val EXTRA_TOKEN = "app.small.airlive.token"
    private const val PREFS = "gate"
    private const val KEY = "token"

    enum class Verdict { RUN, OPEN_ONLY }

    /** The actions that start or change something (the rest only open a screen). */
    val DOING = setOf(
        OutActions.RECORD, OutActions.SESSION, OutActions.BREATHE, OutActions.MARK, OutActions.CONNECT,
        OutActions.BEDTIME, OutActions.FOCUS, OutActions.WORKOUT, Games.TILT, Nudges.OPEN_CIRCUIT, Nudges.OPEN_CALM,
    )

    /** Pure: does this intent ask the app to do something (start, stop, mark), not just show a screen? */
    fun doing(action: String?, data: String?): Boolean = action in DOING || TagUri.parse(data) != null

    /**
     * Pure: the decision (tested). Demo mode runs nothing from outside (C-24). A plain screen opens. An action runs from
     * the app's own doors, or from another app only while automation commands are on and the app is not locked.
     */
    fun decide(doing: Boolean, ownDoor: Boolean, automationOn: Boolean, locked: Boolean, demo: Boolean): Verdict = when {
        demo -> Verdict.OPEN_ONLY
        !doing -> Verdict.RUN
        ownDoor -> Verdict.RUN
        automationOn && !locked -> Verdict.RUN
        else -> Verdict.OPEN_ONLY
    }

    @Synchronized
    fun token(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.getString(KEY, null)?.let { return it }
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val t = b.joinToString("") { String.format("%02x", it) }
        p.edit().putString(KEY, t).apply()
        return t
    }

    /** Marks an intent the app itself builds for one of its doors. */
    fun mark(ctx: Context, i: Intent): Intent = i.putExtra(EXTRA_TOKEN, token(ctx))

    fun ownDoor(ctx: Context, i: Intent): Boolean {
        val got = try { i.getStringExtra(EXTRA_TOKEN) } catch (_: Exception) { null } ?: return false
        return MessageDigest.isEqual(got.toByteArray(), token(ctx).toByteArray())
    }

    /** An intent that Android's NFC dispatch delivered (a real tag read: the Tag object is in it). */
    fun nfcDispatch(i: Intent?): Boolean = try {
        i?.action == NfcAdapter.ACTION_NDEF_DISCOVERED && (
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java) != null
            else oldTag(i)
            )
    } catch (_: Exception) { false }

    @Suppress("DEPRECATION")
    private fun oldTag(i: Intent): Boolean = (i.getParcelableExtra(NfcAdapter.EXTRA_TAG) as? Tag) != null

    /**
     * Critic C-33 (round 2), pure: does MainActivity act on the intent it was created with? Only on a real launch: not
     * when the activity is recreated ([restored]: a font size or display change, split screen, a fold) and not when
     * Android brings the task back from Recents after closing the app (FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY): both carry
     * the first intent again, so a Record shortcut would stop the running recording or a circuit would restart.
     */
    fun freshLaunch(restored: Boolean, flags: Int): Boolean =
        !restored && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

    /** C-33: once acted on, the activity keeps a plain open in its place (nothing to run again). */
    fun spent(i: Intent): Intent = Intent(i).setAction(Intent.ACTION_MAIN).setData(null)

    /** C-33, pure: an intent that still carries something to act on (else it is already a plain open). */
    fun carries(action: String?, hasData: Boolean): Boolean = hasData || (action != null && action != Intent.ACTION_MAIN)

    /**
     * Critic C-50 (d) (round 2): the launcher shortcuts' ids. The removed static shortcuts used "record", "session",
     * "breathe" and "mark"; one the user had pinned stays behind as a disabled manifest shortcut with that id, and dynamic
     * shortcuts reusing an id of it make setDynamicShortcuts throw, leaving the long-press list empty.
     */
    val SHORTCUT_IDS = listOf("door.record", "door.session", "door.breathe", "door.mark")

    /** MainActivity: may this intent's action run? */
    fun allows(ctx: Context, i: Intent): Boolean {
        Out.ensure(ctx)
        return decide(doing(i.action, i.dataString), ownDoor(ctx, i), Out.on(DoorKeys.Z10), Out.state.lock.locked, Demo.active) == Verdict.RUN
    }

    /** H17: the launcher shortcuts, published from the app with the token (static ones would be readable by any app). */
    fun publishShortcuts(ctx: Context) {
        try {
            val list = listOf(
                Triple(SHORTCUT_IDS[0], OutActions.RECORD, Triple(R.string.sc_record, R.string.sc_record_long, R.drawable.out_sc_record)),
                Triple(SHORTCUT_IDS[1], OutActions.SESSION, Triple(R.string.sc_session, R.string.sc_session_long, R.drawable.out_sc_session)),
                Triple(SHORTCUT_IDS[2], OutActions.BREATHE, Triple(R.string.sc_breathe, R.string.sc_breathe_long, R.drawable.out_sc_breathe)),
                Triple(SHORTCUT_IDS[3], OutActions.MARK, Triple(R.string.sc_mark, R.string.sc_mark_long, R.drawable.out_sc_mark)),
            ).map { (id, action, r) ->
                ShortcutInfoCompat.Builder(ctx, id)
                    .setShortLabel(ctx.getString(r.first)).setLongLabel(ctx.getString(r.second))
                    .setIcon(IconCompat.createWithResource(ctx, r.third))
                    .setIntent(mark(ctx, Intent(ctx, MainActivity::class.java).setAction(action)))
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(ctx, list)
        } catch (_: Exception) {}
    }
}
