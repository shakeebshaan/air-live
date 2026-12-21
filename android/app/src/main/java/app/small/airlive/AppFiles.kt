package app.small.airlive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File

/**
 * Critic C-7 (round 1): every file the app writes stays in its private folder. Recordings (second-by-second heart and
 * location) were written to Android/data/app.small.airlive/files, which any app with storage permission reads on
 * Android 8 to 10; shared GPX files stayed there for good and "Delete all" left them. Now:
 * - recordings and their band tables live in files/rec, share-sheet copies in files/share (deleted at the first start
 *   30 minutes after they were made), exports that Downloads cannot take (Android 9 and older) in files/export;
 * - the first start of this build moves the old recordings and exports in and deletes everything else out there;
 * - Delete all also removes the trails, the tracks, the recordings, the doing and phone-steps logs and that folder.
 */
object AppFiles {
    const val AUTH = "app.small.airlive.files"
    /**
     * Shared copies older than this go at the next start. Critic C-50 (e) (round 2): no earlier deletion when the share
     * sheet closes (it was 90 s after): the sheet closes about when the user picks the app, and an app that reads the file late
     * (a slow chat pick, a Drive upload queued offline) found it gone.
     */
    const val SHARE_KEEP_MS = 30 * 60_000L

    fun rec(c: Context): File = File(c.filesDir, "rec").apply { mkdirs() }
    fun share(c: Context): File = File(c.filesDir, "share").apply { mkdirs() }
    fun export(c: Context): File = File(c.filesDir, "export").apply { mkdirs() }
    fun uri(c: Context, f: File): Uri = FileProvider.getUriForFile(c, AUTH, f)

    /** Where Android 9 and older keep an export (no Downloads access without a storage permission). */
    const val EXPORT_WHERE = "Air Live's private folder on this phone"

    /** 6.0 C-142: the words when the share sheet opened on that export (where the user saves it to Files or Drive, or sends it). */
    const val EXPORT_WHERE_SHARED = "the share sheet that opened: save it to Files or Drive there (Android 9 and older give apps no Downloads folder)"

    /** Pure: 6.0 C-142: an export on Android 9 and older opens the share sheet when Air Live is on screen (a tap); the nightly one waits. */
    fun sharesOld(sdk: Int, onScreen: Boolean): Boolean = sdk < 29 && onScreen

    /** Pure: the words for where an Android 9 export went ([shared] = the sheet opened). */
    fun whereOld(shared: Boolean): String = if (shared) EXPORT_WHERE_SHARED else EXPORT_WHERE

    /**
     * 6.0 C-142: below Android 10 an export in files/export is a file no app can reach: with Air Live on screen the share sheet
     * opens on it at once (the FileProvider's export/ path), to save it to Files or Drive or send it. True = it opened.
     */
    fun shareOld(c: Context, f: File, mime: String = "application/zip"): Boolean {
        val e = Engine.peek() ?: return false
        if (!sharesOld(Build.VERSION.SDK_INT, e.isVisible()) || !f.isFile) return false
        return try {
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri(c, f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            Handler(Looper.getMainLooper()).post { try { e.hostOpen(Intent.createChooser(send, "Save or send ${f.name}")) } catch (_: Exception) {} }
            true
        } catch (_: Exception) { false }
    }

    /** Pure: which old external file moves in (true) and which is deleted (false). */
    fun keepsOld(name: String, isDir: Boolean): Boolean =
        if (isDir) name == "export"
        else (name.startsWith("airlive-") && (name.endsWith(".csv") || name.endsWith(".txt"))) ||
            (name.startsWith("airlive-") && name.endsWith(".zip"))

    /**
     * Pure (files only): moves what [keepsOld] keeps from [ext] into [rec] (recordings) and [export] (exports), deletes the
     * rest. Returns moved to deleted counts.
     */
    fun moveOut(ext: File, rec: File, export: File, skip: Set<String> = emptySet()): Pair<Int, Int> {
        var moved = 0
        var deleted = 0
        for (f in ext.listFiles().orEmpty()) {
            try {
                if (f.absolutePath in skip) continue
                if (f.isDirectory && keepsOld(f.name, true)) {
                    var left = false
                    for (z in f.listFiles().orEmpty()) {
                        if (z.isFile && keepsOld(z.name, false)) { if (move(z, File(export.apply { mkdirs() }, z.name))) moved++ else left = true }
                        else if (z.deleteRecursively()) deleted++
                    }
                    if (!left) f.deleteRecursively()
                } else if (f.isFile && keepsOld(f.name, false) && !f.name.endsWith(".zip")) {
                    if (move(f, File(rec.apply { mkdirs() }, f.name))) moved++
                } else if (f.deleteRecursively()) deleted++
            } catch (_: Exception) {}
        }
        return moved to deleted
    }

    /**
     * Critic C-39 (round 2), pure (files only): moves [from] to [to] without ever losing it. Before, a rename across
     * mounts fell back to a copy straight to the final name (an app killed mid-copy left a part there), and on the next
     * start an existing target deleted the whole original. Now: a rename when it works; else a copy to "<name>.part",
     * its length checked, renamed into place, and only then the source deleted. A target already there is a finished
     * move only when its length matches (then the source goes); a different file of that name keeps both, the moved one
     * under a free name. Returns where the file now is; null = the source stays where it was (tried again at the next
     * start).
     */
    fun moveTo(from: File, to: File): File? {
        if (!from.isFile) return null
        var dest = to
        if (dest.exists()) {
            if (dest.isFile && dest.length() == from.length()) return dest.takeIf { from.delete() }
            dest = free(to) ?: return null
        }
        if (from.renameTo(dest)) return dest
        val part = File(dest.parentFile, dest.name + ".part")
        return try {
            from.copyTo(part, overwrite = true)
            if (part.length() != from.length() || !part.renameTo(dest)) { part.delete(); null }
            else { from.delete(); dest }
        } catch (_: Exception) { part.delete(); null }
    }

    fun move(from: File, to: File): Boolean = moveTo(from, to) != null

    /** "name-2.csv", "name-3.csv" ...: the first name not taken next to [to]. */
    private fun free(to: File): File? {
        val dot = to.name.lastIndexOf('.').takeIf { it > 0 } ?: to.name.length
        val base = to.name.substring(0, dot)
        val ext = to.name.substring(dot)
        return (2..99).asSequence().map { File(to.parentFile, "$base-$it$ext") }.firstOrNull { !it.exists() }
    }

    /**
     * C-39: the external log of a recording Android stopped mid-session, moved in before the recorder opens it again
     * (Engine.pickUp): the background mover must never copy and delete a file that is being appended to. Returns the
     * file to append to: the moved one, or the external one where the move failed (the mover then leaves it alone).
     */
    fun claimLog(c: Context, log: File): File {
        val app = c.applicationContext ?: c
        val ext = try { app.getExternalFilesDir(null) } catch (_: Exception) { null } ?: return log
        if (log.parentFile?.absolutePath != ext.absolutePath || !log.isFile) return log
        return moveTo(log, File(rec(app), log.name)) ?: log
    }

    /** First start of this build (and every start after: cheap when the folder is empty), off the main thread. */
    fun moveOutOnce(c: Context) {
        val app = c.applicationContext ?: c
        Thread {
            try {
                val ext = app.getExternalFilesDir(null)
                // C-39: a recording picked up from its external log (the move failed there) keeps writing it: left alone
                val busy = setOfNotNull(Reliable.pending(app)?.log)
                if (ext != null && !ext.list().isNullOrEmpty()) moveOut(ext, rec(app), export(app), busy)
            } catch (_: Exception) {}
            sweep(share(app), System.currentTimeMillis() - SHARE_KEEP_MS)
        }.apply { isDaemon = true; name = "airlive-files"; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Deletes the share copies last written at or before [before]. */
    fun sweep(dir: File, before: Long) {
        for (f in dir.listFiles().orEmpty()) try { if (f.lastModified() <= before) f.deleteRecursively() } catch (_: Exception) {}
    }

    /**
     * The share sheet closed (MainActivity's result). C-50 (e): nothing is deleted now: the copies go at a start 30
     * minutes on ([SHARE_KEEP_MS], [moveOutOnce]); this sweeps only copies already older than that.
     */
    fun shareClosed(c: Context) {
        val app = c.applicationContext ?: c
        Thread { sweep(share(app), System.currentTimeMillis() - SHARE_KEEP_MS) }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** The folders and files "Delete all" removes besides each part's own (C-7). */
    val HISTORY_DIRS = listOf("trails", "tracks", "rec", "share", "export")
    val HISTORY_FILES = listOf("doing.csv", "phonesteps.csv", "towns.csv", "weather.csv", "wifi.csv", "wifilog.csv", "recovery.csv", "reclog.csv", "powerlog.csv")

    /** Pure (files only): Delete all's sweep of [root], keeping the files of a recording still running ([keep], absolute paths). */
    fun wipeHistory(root: File, keep: Set<String>) {
        for (d in HISTORY_DIRS) File(root, d).walkBottomUp().forEach { f ->
            if (f.absolutePath !in keep && (f.isFile || f.list().isNullOrEmpty())) try { f.delete() } catch (_: Exception) {}
        }
        for (n in HISTORY_FILES) try { File(root, n).delete() } catch (_: Exception) {}
    }

    /**
     * 6.0 C-140: what Delete all also takes that each part's own Cleared does not: heart tests, the named places (Home's spot),
     * Google's cached readings ([PRIVATE_FILES]); the phone's own logs (calls, noise, Wi-Fi, the Quick log), Weight's typed
     * weigh-ins, meals and fasts, the rooms and the AI request log ([PRIVATE_DIRS], emptied but kept: their stores hold the
     * folder open). The AI key ([KEEP]) stays, like the Google sign-in in cloud/: settings, not history.
     */
    val PRIVATE_FILES = listOf("lab.csv", "places.csv", "cloud/readings.json")
    val PRIVATE_DIRS = listOf("phone", "burn", "rooms", "ai")
    val KEEP = setOf("ai/key.bin")

    /** Pure (files only): C-140's sweep of [root] (see [PRIVATE_FILES]). */
    fun wipePrivate(root: File) {
        for (n in PRIVATE_FILES) try { File(root, n).delete() } catch (_: Exception) {}
        for (d in PRIVATE_DIRS) for (f in File(root, d).listFiles().orEmpty()) {
            if ("$d/${f.name}" !in KEEP) try { f.deleteRecursively() } catch (_: Exception) {}
        }
    }

    /** 6.0 C-140: Delete all's confirm says what goes, that Health Connect has none of it but the band's readings, and what stays. */
    // one literal: the Hindi, Telugu and Urdu rows look it up whole
    const val DELETE_ALL_SAYS = "Everything Air Live kept on this phone goes: every day, score and minute, every recording with its route and heart rate, trails and named places (Home too), notes, experiments, heart tests, blood pressure and blood tests, food, medicine, weigh-ins and strength logs, the Quick log and the phone's own logs, rooms, the strap pairing, the AI request log and the exports. Health Connect keeps only its own copy of the band's readings, which Air Live reads again; none of the rest is there. Your settings, the AI key and the Google sign-in stay."

    /** Delete all: the old external folder too (anything an older build left there). */
    fun wipeExternal(c: Context) {
        try { c.getExternalFilesDir(null)?.listFiles()?.forEach { it.deleteRecursively() } } catch (_: Exception) {}
    }
}
