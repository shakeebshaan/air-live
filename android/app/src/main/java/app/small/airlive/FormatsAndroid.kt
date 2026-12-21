package app.small.airlive

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/*
 * Air Live 4.14 fork C, the Android side of Z6 and Z7: the part on the outside hub, the reads (the engine's kept day
 * lines and one day's band minutes at a time, through the history's own store), and the two places a file can go:
 * Downloads > Air Live (MediaStore, Android 10+, no permission) or the document Android's Create document picker made
 * (no permission: the picker grants that one file). All work on one background thread. Nothing is sent anywhere.
 */

object FormatsPart : OutPart {
    private var app: Context? = null
    /** One background thread for every export and digest (never the main thread, never per frame). */
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "airlive-formats").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private fun put(f: (FormatsUi) -> FormatsUi) = Out.set { it.copy(formats = f(it.formats)) }
    private fun dir(a: Context) = File(a.filesDir, "formats")

    override fun init(app: Context) {
        this.app = app
        put { it.copy(ready = true) }
        io.execute {
            val last = try { File(dir(app), "last.txt").takeIf { it.exists() }?.zText()?.let { OpenLast.parse(it) } } catch (_: Exception) { null }
            if (last != null) put { it.copy(last = last) }
        }
    }

    override fun cmd(c: OutCmd) {
        val f = (c as? OutCmd.Formats)?.c ?: return
        if (f == FormatsCmd.Cleared) { put { FormatsUi(ready = true) }; return }
        val a = app ?: return
        when (f) {
            is FormatsCmd.Export -> export(a, f.fmt, f.span, null)
            is FormatsCmd.ExportTo -> export(a, f.fmt, f.span, f.uri)
            is FormatsCmd.Digest -> digest(f.days)
            is FormatsCmd.DigestTo -> saveDigest(a, f.uri)
            FormatsCmd.Cleared -> {}
        }
    }

    // ---------------------------------------------------------------- Z6

    private fun export(a: Context, fmt: OpenFmt, span: OpenSpan, uri: String?) {
        if (Out.state.formats.running != null) return
        val e = Engine.peek() ?: run { put { it.copy(error = "Open Air Live once, then try again.") }; return }
        val band = Out.ui().device?.takeIf { it.isNotBlank() } ?: "Fitbit Air"
        put { it.copy(running = fmt, done = 0, all = 0, error = null) }
        io.execute {
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            try {
                val days = e.dayRecs()
                val src = object : OpenSource {
                    override val days: List<DayRec> = days
                    override fun minutes(d: LocalDate): Minutes? = try { e.minutesRange(d, d)[d] } catch (_: Exception) { null }
                }
                // calendar days: the minutes are kept by calendar day
                val dates = OpenExport.dates(span, LocalDate.now(zone), days.minOfOrNull { it.date })
                var tick = 0L
                val progress = { k: Int, n: Int ->
                    val t = SystemClock.elapsedRealtime()
                    if (k == n || t - tick > 250) { tick = t; put { it.copy(done = k, all = n) } }
                }
                val meta = OpenMeta(now, zone, band)
                val name = OpenExport.name(fmt, span, now, zone)
                val (r, where, saved) = if (uri == null) {
                    val (res, w) = FormatsDroid.toDownloads(a, name, "application/zip") { out -> OpenExport.write(fmt, src, dates, meta, out, progress) }
                    Triple(res, w, name)
                } else {
                    val res = FormatsDroid.toDocument(a, uri) { out -> OpenExport.write(fmt, src, dates, meta, out, progress) }
                    Triple(res, "the place you picked", FormatsDroid.nameOf(a, uri) ?: name)
                }
                val last = OpenLast(now.toEpochMilli(), fmt, span, saved, where, r.bytes, r.days, r.minuteDays, r.minutes)
                FormatsDroid.writeAtomic(File(dir(a), "last.txt"), last.line())
                put { it.copy(running = null, last = last, error = null) }
            } catch (ex: Exception) {
                put { it.copy(running = null, error = "The export could not be saved: " + (ex.message ?: ex.javaClass.simpleName)) }
            }
        }
    }

    // ---------------------------------------------------------------- Z7

    private fun digest(days: Int) {
        // another span: the old file goes from the screen at once (it would show under the new span's label)
        put { it.copy(digestBusy = true, digest = it.digest.takeIf { _ -> it.digestDays == days }, digestDays = days, digestMsg = null) }
        io.execute {
            try {
                val e = Engine.peek()
                val recs = e?.dayRecs()
                if (e == null || recs == null) { put { it.copy(digestBusy = false, digest = null, digestMsg = "Open Air Live once, then try again.") }; return@execute }
                val zone = ZoneId.systemDefault()
                // day 0 is the day you are living (4.13 V10), as in the AI insights' requests
                val today = DayClock.dayOf(Instant.now(), zone)
                val text = Digest.build(AiInput.from(Out.ui(), recs, e.hist.scoreMap(), today, zone), days, AiGroups.offIn(Out.state))
                put { it.copy(digestBusy = false, digest = text, digestDays = days, digestMsg = null) }
            } catch (ex: Exception) {
                put { it.copy(digestBusy = false, digestMsg = "The digest could not be made: " + (ex.message ?: ex.javaClass.simpleName)) }
            }
        }
    }

    private fun saveDigest(a: Context, uri: String) {
        val text = Out.state.formats.digest ?: return
        io.execute {
            val msg = try {
                FormatsDroid.toDocument(a, uri) { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
                "Saved as ${FormatsDroid.nameOf(a, uri) ?: "the file you picked"}."
            } catch (ex: Exception) { "Not saved: " + (ex.message ?: ex.javaClass.simpleName) }
            put { it.copy(digestMsg = msg) }
        }
    }
}

/** Where a Z6 / Z7 file goes. */
object FormatsDroid {
    private const val FOLDER = "Air Live"

    /** Downloads/Air Live on Android 10+ (MediaStore: no permission); the app's own external folder before. */
    fun <T> toDownloads(ctx: Context, name: String, mime: String, body: (OutputStream) -> T): Pair<T, String> {
        if (Build.VERSION.SDK_INT >= 29) {
            val r = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("Downloads refused the file")
            try {
                val res = (r.openOutputStream(uri) ?: throw IllegalStateException("Downloads gave no file")).buffered().use { body(it) }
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
        return res to AppFiles.whereOld(AppFiles.shareOld(ctx, f, mime)) // 6.0 C-142: the share sheet, with Air Live on screen
    }

    /** The document Android's Create document picker made. */
    fun <T> toDocument(ctx: Context, uri: String, body: (OutputStream) -> T): T =
        (ctx.contentResolver.openOutputStream(Uri.parse(uri), "w") ?: throw IllegalStateException("The picked place gave no file")).buffered().use { body(it) }

    /** The picked document's name as the picker shows it. */
    fun nameOf(ctx: Context, uri: String): String? = try {
        ctx.contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) { null }

    /** A small file written whole (tmp + rename), in the app's private folder. */
    fun writeAtomic(f: File, text: String) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}
