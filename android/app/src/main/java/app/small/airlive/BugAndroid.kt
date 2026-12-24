package app.small.airlive

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.ContextCompat
import java.io.File

/*
 * 6.0.1 bug button, the Android side: the switch and the spot kept in Air Live's own preferences, the one cache JPEG
 * (cache/bug/, deleted at the next report; at app start only once older than AppFiles.SHARE_KEEP_MS), the share intent
 * and the share sheet's word that an app was picked. No permission, no network.
 */

/** Settings > Bug button and the button's spot, kept across restarts. */
class BugPrefs(private val p: SharedPreferences) : BugStore {
    constructor(c: Context) : this(c.applicationContext.getSharedPreferences("bug", Context.MODE_PRIVATE))

    override fun on(): Boolean = p.getBoolean("on", true)
    override fun spot(): BugSpot = BugSpot(p.getFloat("fx", BugSpot.DEFAULT.fx), p.getFloat("fy", BugSpot.DEFAULT.fy), p.getInt("dock", BugSpot.DEFAULT.dock).coerceIn(-1, 1))
    override fun saveOn(on: Boolean) { p.edit().putBoolean("on", on).apply() }
    override fun saveSpot(s: BugSpot) { p.edit().putFloat("fx", s.fx).putFloat("fy", s.fy).putInt("dock", s.dock).apply() }
}

object BugShare {
    /** The report's picture: at most this wide (a phone screen), JPEG quality [QUALITY]. */
    const val MAX_WIDTH = 1080
    const val QUALITY = 85
    /** The FileProvider's cache-path (res/xml/file_paths.xml "bug"). */
    const val DIR = "bug"

    fun dir(c: Context): File = File(c.cacheDir, DIR)

    /** The last report's JPEG goes (a new report). Any thread. */
    fun clear(c: Context) { dir(c).listFiles()?.forEach { try { it.delete() } catch (_: Exception) {} } }

    /**
     * Report pictures older than [keepMs] go; newer ones stay (critic C-3: an app that reads the picture late, a Drive
     * upload queued offline, still finds it after Air Live restarts). Any thread.
     */
    fun prune(dir: File, nowMs: Long, keepMs: Long = AppFiles.SHARE_KEEP_MS) {
        dir.listFiles()?.forEach { f -> try { if (nowMs - f.lastModified() > keepMs) f.delete() } catch (_: Exception) {} }
    }

    /** The app start: report pictures older than the share keep time go, off the main thread. */
    fun pruneAsync(c: Context) {
        val app = c.applicationContext ?: c
        Thread { prune(dir(app), System.currentTimeMillis()) }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * The picture as the one JPEG in cache/bug (the one before it deleted first). A GPU-held picture is copied to a plain
     * one first; wider than [MAX_WIDTH] is scaled down. Off the main thread. Null when it could not be written.
     */
    fun write(c: Context, picture: Bitmap, nowMs: Long): File? = try {
        clear(c)
        val d = dir(c).apply { mkdirs() }
        val soft = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture
        val out = if (soft.width > MAX_WIDTH) Bitmap.createScaledBitmap(soft, MAX_WIDTH, (soft.height.toLong() * MAX_WIDTH / soft.width).toInt().coerceAtLeast(1), true) else soft
        val f = File(d, "air-live-report-$nowMs.jpg")
        f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        if (out !== soft) out.recycle()
        if (soft !== picture) soft.recycle()
        f
    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }

    fun uri(c: Context, f: File): Uri = AppFiles.uri(c, f)

    /** ACTION_SEND exactly as [BugShareSpec] says: the JPEG through the FileProvider with a read grant only, and the text. */
    fun intent(send: BugSend, picture: Uri?): Intent = Intent(send.action).apply {
        type = send.type
        putExtra(Intent.EXTRA_TEXT, send.text)
        if (send.hasPicture && picture != null) {
            putExtra(Intent.EXTRA_STREAM, picture)
            // the share sheet's preview and the grant to the app picked both come from the clip
            clipData = ClipData.newRawUri(null, picture)
            if (send.readGrant) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Android's share sheet (messaging apps put recent chats on top), titled [title]; [picked] hears an app picked. */
    fun chooser(i: Intent, title: String = BugShareSpec.TITLE, picked: IntentSender? = null): Intent = Intent.createChooser(i, title, picked)
}

/**
 * The share sheet's word that an app was picked (createChooser's IntentSender): the share went, so the kept note goes
 * (BugNow.clearDraft). Backing out of the share sheet sends nothing, so the note stays for the next tap. A receiver of
 * Air Live's own, not exported, registered once while the process lives; no permission.
 */
object BugPicked {
    const val ACTION = "app.small.airlive.BUG_PICKED"
    @Volatile private var registered = false

    fun sender(c: Context): IntentSender? = try {
        val app = c.applicationContext ?: c
        synchronized(this) {
            if (!registered) {
                ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) { BugNow.clearDraft() }
                }, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
                registered = true
            }
        }
        PendingIntent.getBroadcast(app, 41, Intent(ACTION).setPackage(app.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE).intentSender
    } catch (_: Exception) { null }
}
