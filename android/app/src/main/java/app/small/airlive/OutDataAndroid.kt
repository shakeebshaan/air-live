package app.small.airlive

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.MindfulnessSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId

/* Air Live 4.3, fork DATA: the Android side of H12 (export sink, nightly job), H19 (Health Connect writer) and I5 (tags). */

// ---------------------------------------------------------------- I5: a tag opened Air Live

/**
 * An NFC tag holding airlive://do/<what> opens this (no screen of its own): it opens Air Live with the tag's action
 * (the app on screen starts it: a recording, a test) and finishes at once.
 */
class TagActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data?.toString() ?: NfcRead.uri(intent)
        val what = TagUri.parse(uri)
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (what != null) open.action = what.action
        // C-6: only a real tag read (Android's NFC dispatch hands the Tag) carries the app's token; anything else that
        // calls this activity opens the app, and the action waits for the automation switch
        if (what != null && OutGate.nfcDispatch(intent)) OutGate.mark(this, open)
        try { startActivity(open) } catch (_: Exception) {}
        finish()
    }
}

/** I5: the link in a tag's NDEF message (the first URI record), when Android hands the message rather than the data. */
object NfcRead {
    fun uri(i: Intent?): String? = try {
        @Suppress("DEPRECATION")
        val msgs = i?.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
        msgs?.filterIsInstance<NdefMessage>()?.flatMap { it.records.toList() }?.firstNotNullOfOrNull { it.toUri()?.toString() }
    } catch (_: Exception) { null }
}

/** I5: the phone's NFC (present, on). */
object NfcState {
    fun read(ctx: Context, old: NfcUi): NfcUi {
        val a = try { NfcAdapter.getDefaultAdapter(ctx) } catch (_: Exception) { null }
        return old.copy(has = a != null, enabled = a?.isEnabled == true)
    }
}

/** I5: writes one tag while the screen waits (reader mode on the activity; other NFC handling pauses meanwhile). */
object NfcWrite {
    private const val FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V

    fun start(act: Activity, what: TagDo, done: (Boolean, String) -> Unit) {
        val a = NfcAdapter.getDefaultAdapter(act) ?: return done(false, "This phone has no NFC.")
        if (!a.isEnabled) return done(false, "NFC is off. Turn it on in the phone's settings, then try again.")
        // the tag arrives on a binder thread: write it there, show the words on the main thread
        a.enableReaderMode(act, { tag -> val (ok, words) = write(tag, what); act.runOnUiThread { done(ok, words) } }, FLAGS, null)
    }

    fun stop(act: Activity) {
        try { NfcAdapter.getDefaultAdapter(act)?.disableReaderMode(act) } catch (_: Exception) {}
    }

    /** The link record plus Air Live's application record (Android opens Air Live for it). */
    fun message(what: TagDo): NdefMessage = NdefMessage(arrayOf(NdefRecord.createUri(TagUri.of(what)), NdefRecord.createApplicationRecord("app.small.airlive")))

    private fun write(tag: Tag, what: TagDo): Pair<Boolean, String> {
        val msg = message(what)
        val r = try {
            val ndef = Ndef.get(tag)
            if (ndef != null) {
                ndef.connect()
                try {
                    when {
                        !ndef.isWritable -> false to "This tag is locked and cannot be written."
                        ndef.maxSize < msg.byteArrayLength -> false to "This tag is too small (${ndef.maxSize} bytes; it needs ${msg.byteArrayLength})."
                        else -> { ndef.writeNdefMessage(msg); true to "Tag written: ${what.label}. Tap the phone on it to start." }
                    }
                } finally { try { ndef.close() } catch (_: Exception) {} }
            } else {
                val f = NdefFormatable.get(tag)
                if (f == null) false to "This tag cannot hold a link (not an NDEF tag)."
                else {
                    f.connect()
                    try { f.format(msg); true to "Tag written: ${what.label}. Tap the phone on it to start." } finally { try { f.close() } catch (_: Exception) {} }
                }
            }
        } catch (e: Exception) {
            false to "The tag moved away before it was written. Hold it still against the back of the phone and try again."
        }
        return r
    }
}

// ---------------------------------------------------------------- H12: where the export goes, the nightly job

/** H12: Downloads/Air Live on Android 10+ (MediaStore: no permission, no picker); the app's own external folder before. */
object ExportSink {
    private const val FOLDER = "Air Live"

    /** Writes [name] with [body]; returns its result and where it went (words for the screen). */
    fun write(ctx: Context, name: String, body: (OutputStream) -> ExportResult): Pair<ExportResult, String> {
        if (Build.VERSION.SDK_INT >= 29) {
            val r = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("Downloads refused the file")
            try {
                val res = (r.openOutputStream(uri) ?: throw IllegalStateException("Downloads gave no file")).use { body(it.buffered()) }
                r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                return res to "Downloads > $FOLDER"
            } catch (e: Exception) {
                try { r.delete(uri, null, null) } catch (_: Exception) {}
                throw e
            }
        }
        val dir = AppFiles.export(ctx) // C-7: private (Android 9 and older: no Downloads without a storage permission)
        val f = File(dir, name)
        val res = f.outputStream().buffered().use { body(it) }
        return res to AppFiles.whereOld(AppFiles.shareOld(ctx, f)) // 6.0 C-142: the share sheet, with Air Live on screen
    }

    /** Keeps the newest [ExportPlan.KEEP] exports Air Live made; deletes older ones (its own files only). */
    fun prune(ctx: Context) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val r = ctx.contentResolver
                val found = HashMap<String, Long>()
                r.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("Download/$FOLDER%", "airlive-export-%"), null,
                )?.use { c -> while (c.moveToNext()) found[c.getString(1)] = c.getLong(0) }
                for (n in ExportPlan.prune(found.keys.toList())) found[n]?.let { id ->
                    r.delete(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), null, null)
                }
            } else {
                val dir = AppFiles.export(ctx)
                ExportPlan.prune(dir.list()?.toList().orEmpty()).forEach { File(dir, it).delete() }
            }
        } catch (_: Exception) {}
    }
}

/** H12: the nightly export (Android runs it once a day while the phone charges and the battery is not low). */
class ExportJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val ctx = applicationContext
        // round 7 C-173: a job kept from before on Android 9 and older ends itself: its zip would sit where no app can reach it
        if (!ExportPlan.nightOk(Build.VERSION.SDK_INT)) { schedule(ctx, false); return false }
        Pwr.ran(ctx, PwrPart.JOB_EXPORT, 0)
        Thread {
            try { DataOut.exportBlocking(ctx, night = true) } catch (_: Exception) {}
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        const val JOB_ID = 4312

        fun schedule(ctx: Context, on: Boolean) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            // round 7 C-173: no nightly export below Android 10 (ExportPlan.nightOk); Settings says so
            if (!on || !ExportPlan.nightOk(Build.VERSION.SDK_INT)) { js.cancel(JOB_ID); return }
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, ExportJob::class.java))
                .setPeriodic(24 * 3_600_000L, 6 * 3_600_000L)
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build()
            try { js.schedule(job) } catch (_: Exception) {}
        }
    }
}

// ---------------------------------------------------------------- H19: Air Live's own records in Health Connect

@OptIn(ExperimentalMindfulnessSessionApi::class)
class HealthWriter(private val ctx: Context) {
    companion object {
        const val ROUTE = HealthPermission.PERMISSION_WRITE_EXERCISE_ROUTE
    }

    private val client by lazy { HealthConnectClient.getOrCreate(ctx) }

    fun available(): Boolean = HealthConnectClient.getSdkStatus(ctx, HealthReader.PROVIDER) == HealthConnectClient.SDK_AVAILABLE

    fun mindfulSupported(): Boolean = try {
        client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_MINDFULNESS_SESSION) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    } catch (_: Exception) { false }

    fun exercisePermission(): String = HealthPermission.getWritePermission(ExerciseSessionRecord::class)
    fun mindfulPermission(): String = HealthPermission.getWritePermission(MindfulnessSessionRecord::class)

    /** The three write permissions (mindfulness only where this phone's Health Connect has it). */
    fun permissions(): Set<String> = setOfNotNull(exercisePermission(), ROUTE, if (mindfulSupported()) mindfulPermission() else null)

    suspend fun granted(): Set<String> = client.permissionController.getGrantedPermissions()

    private fun device() = Device(type = Device.TYPE_PHONE, manufacturer = Build.MANUFACTURER, model = Build.MODEL)

    /** Inserts (or, for an id written before, replaces) each item as Air Live's own record. */
    suspend fun write(items: List<HcItem>) {
        if (items.isEmpty()) return
        val zone = ZoneId.systemDefault()
        val recs: List<Record> = items.map { i ->
            val a = Instant.ofEpochMilli(i.start)
            val b = Instant.ofEpochMilli(i.end)
            val meta = Metadata.activelyRecorded(device(), i.id, 1L)
            when (i.kind) {
                HcKind.EXERCISE -> ExerciseSessionRecord(
                    startTime = a, startZoneOffset = zone.rules.getOffset(a), endTime = b, endZoneOffset = zone.rules.getOffset(b),
                    metadata = meta, exerciseType = i.type, title = i.title, notes = i.notes,
                    exerciseRoute = i.route.takeIf { it.size >= 2 }?.let { pts ->
                        ExerciseRoute(pts.map { p ->
                            ExerciseRoute.Location(Instant.ofEpochMilli(p.t), p.lat, p.lon, Length.meters(p.acc.toDouble()), null, p.alt?.let { Length.meters(it) })
                        })
                    },
                )
                HcKind.MINDFUL -> MindfulnessSessionRecord(
                    startTime = a, startZoneOffset = zone.rules.getOffset(a), endTime = b, endZoneOffset = zone.rules.getOffset(b),
                    metadata = meta, mindfulnessSessionType = i.type, title = i.title, notes = i.notes,
                )
            }
        }
        client.insertRecords(recs)
    }

    /** Deletes what Air Live wrote (by its client ids); Google Health's records are never touched. */
    suspend fun remove(ids: Set<String>) {
        val rec = ids.filter { it.startsWith("airlive.recording.") }
        val br = ids.filter { it.startsWith("airlive.breathing.") }
        if (rec.isNotEmpty()) client.deleteRecords(ExerciseSessionRecord::class, emptyList(), rec)
        if (br.isNotEmpty() && mindfulSupported()) client.deleteRecords(MindfulnessSessionRecord::class, emptyList(), br)
    }
}
