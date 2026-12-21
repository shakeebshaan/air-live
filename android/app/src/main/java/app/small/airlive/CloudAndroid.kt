package app.small.airlive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.time.Instant
import java.time.ZoneId

/*
 * Air Live 4.4 the Google account's Android glue: the encrypted client and sign-in (Android Keystore), the browser for
 * Google's sign-in page, the backup zip (the same one Export everything makes, keys left out) and its upload, a
 * download into Downloads > Air Live, and the nightly backup job.
 */
object CloudDroid {
    /** The core with this phone's encrypted stores: files named "secret" / "token" so the export's key filter also skips them. */
    fun core(ctx: Context): CloudCore {
        val dir = File(ctx.filesDir, "cloud")
        return CloudCore(
            KeystoreVault(File(dir, "client-secret.bin"), alias = "airlive_google_client"),
            KeystoreVault(File(dir, "token.bin"), alias = "airlive_google_token"),
            dir,
        )
    }

    /** Opens Google's sign-in page in the phone's browser (not inside the app: Google refuses embedded pages). */
    fun openBrowser(ctx: Context, url: String): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) { false }

    /** C-50 (a): one backup at a time in this process (the nightly job and Back up now). */
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * I4: makes the export zip in the app's cache, uploads it, deletes it. True = backed up. Runs off the main thread.
     * Critic C-50 (a) (round 2): the sign-in is checked before the zip is made (a signed-out or ended sign-in built the
     * full zip every night and failed after; signed out, the nightly job now cancels itself); one run at a time by an
     * atomic flag (the screen's flag was set by a post, so Back up now during the nightly run wrote the same zip from two
     * threads), each run in its own temporary file.
     */
    fun backupBlocking(ctx: Context, night: Boolean): Boolean {
        Out.ensure(ctx)
        val app = ctx.applicationContext ?: ctx
        val core = CloudAccount.core(app)
        if (!running.compareAndSet(false, true)) return false
        try {
            return backupOnce(app, core, night)
        } finally {
            running.set(false)
        }
    }

    private fun backupOnce(app: Context, core: CloudCore, night: Boolean): Boolean {
        val what = if (night) "Last night's backup" else "The backup"
        CloudAccount.state { it.copy(backingUp = true, error = null, note = null) }
        var made: File? = null
        try {
            val signIn = core.access()
            if (signIn.v == null) {
                if (BackupGate.cancels(signIn.err)) BackupJob.schedule(app, false)
                CloudAccount.state { it.copy(backingUp = false, error = "$what did not start. " + (signIn.err?.text ?: CloudError.SignedOut.text)) }
                return false
            }
            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            // a run cut off by Android left its zip: only this process writes them, and only one run is on
            app.cacheDir.listFiles()?.filter { it.name.startsWith(BackupGate.TMP_PREFIX) }?.forEach { it.delete() }
            val tmp = File.createTempFile(BackupGate.TMP_PREFIX, ".zip", app.cacheDir).also { made = it }
            try {
                tmp.outputStream().buffered().use { ExportWriter.write(app.filesDir, it, now, zone) }
            } catch (e: Exception) {
                CloudAccount.state { it.copy(backingUp = false, error = CloudError.Saving(e.message ?: e.javaClass.simpleName).text) }
                return false
            }
            val name = DriveApi.name(now, zone)
            val got = core.backup(name, tmp.length()) { out -> tmp.inputStream().use { it.copyTo(out) } }
            if (got.err != null) {
                CloudAccount.state { it.copy(backingUp = false, error = "$what did not reach Google Drive. ${got.err.text}") }
                return false
            }
            CloudAccount.backedUp(now.toEpochMilli(), name, tmp.length())
            val list = core.list()
            CloudAccount.state { it.copy(backingUp = false, backups = list.v ?: it.backups, note = if (night) null else "Backed up to your Google Drive.") }
            return true
        } catch (e: Exception) {
            CloudAccount.state { it.copy(backingUp = false, error = "$what stopped: " + (e.message ?: e.javaClass.simpleName)) }
            return false
        } finally {
            made?.delete()
        }
    }

    /** I4: saves one backup to Downloads > Air Live (Android 10+; the app's own folder before). Runs off the main thread. */
    fun download(ctx: Context, id: String, name: String) {
        val core = CloudAccount.core(ctx)
        CloudAccount.state { it.copy(busy = "Downloading $name…", error = null, note = null) }
        var err: CloudError? = null
        var where = ""
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val r = ctx.contentResolver
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Air Live")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("Downloads refused the file")
                err = core.download(id) { inp -> r.openOutputStream(uri)?.use { inp.copyTo(it) } }
                if (err == null) r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                else r.delete(uri, null, null)
                where = "Downloads > Air Live"
            } else {
                val dir = AppFiles.export(ctx) // C-7: private (Android 9 and older: no Downloads without a storage permission)
                val f = File(dir, name)
                err = core.download(id) { inp -> f.outputStream().use { inp.copyTo(it) } }
                if (err != null) f.delete()
                where = AppFiles.whereOld(err == null && AppFiles.shareOld(ctx, f)) // 6.0 C-142: the share sheet
            }
        } catch (e: Exception) {
            CloudAccount.state { it.copy(busy = null, error = "The download could not be saved: " + (e.message ?: e.javaClass.simpleName)) }
            return
        }
        CloudAccount.state { it.copy(busy = null, error = err?.text, note = if (err == null) "Saved $name to $where." else null) }
    }
}

/** I4: the nightly backup to the app's hidden folder on the user's own Google Drive (switch on + signed in). */
class BackupJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val ctx = applicationContext
        Pwr.ran(ctx, PwrPart.JOB_BACKUP, 0)
        Out.ensure(ctx)
        if (!Out.on("i4.on")) return false
        Thread {
            try { CloudDroid.backupBlocking(ctx, night = true) } catch (_: Exception) {}
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        const val JOB_ID = 4401

        /** Once a day on an unmetered network (Wi-Fi) while charging with the battery not low; [on] false cancels it. */
        fun schedule(ctx: Context, on: Boolean) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (!on) { js.cancel(JOB_ID); return }
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, BackupJob::class.java))
                .setPeriodic(24 * 3_600_000L, 6 * 3_600_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build()
            try { js.schedule(job) } catch (_: Exception) {}
        }
    }
}

/** C-50 (a), pure: the backup's sign-in rules. */
object BackupGate {
    const val TMP_PREFIX = "cloud-backup-"
    /** Signed out, no client saved, or a sign-in Google ended: the nightly job stops until the user signs in again. */
    fun cancels(err: CloudError?): Boolean = err == CloudError.SignedOut || err == CloudError.NotSetUp || err == CloudError.Ended
}
