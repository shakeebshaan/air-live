package app.small.airlive

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.math.max

/*
 * Air Live 4.12 fork R, the Android glue: the part's files (filesDir/outing: pauses.csv and pins.csv, private, no backup,
 * written whole through a temporary file, on one background thread), the photo picker's answers (when each photo was
 * taken), the read access Android grants to a picked photo, small thumbnails (made from the photo, never a copy of it) and
 * the phone's own camera app. No camera or media permission: the camera app takes the photo, the system photo picker hands
 * over only the photos you choose.
 */

object OutingStore {
    private const val PAUSES = "pauses.csv"
    private const val PINS = "pins.csv"
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "outing-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    @Volatile private var dir: File? = null
    /** The pins as the file has them (only the pool thread touches it). */
    private var pins: List<PhotoPin> = emptyList()

    /** The pauses, read now (a small file the shown route's numbers need from the start); the pins and the step sensor on the
     *  part's thread. */
    fun init(app: Context): List<Pair<Long, Long>> {
        val d = File(app.filesDir, "outing")
        dir = d
        val pauses = PauseMath.norm(read(File(d, PAUSES)).mapNotNull(PauseMath::parse))
        pool.execute {
            val loaded = read(File(d, PINS)).mapNotNull(PhotoPin::parse)
            pins = loaded
            val steps = try {
                (app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
            } catch (_: Exception) { null }
            Out.set { it.copy(outing = it.outing.copy(ready = true, pins = loaded, stepSensor = steps)) }
        }
        return pauses
    }

    fun savePauses(spans: List<Pair<Long, Long>>) {
        val d = dir ?: return
        pool.execute { write(File(d, PAUSES), spans.map(PauseMath::line)) }
    }

    /** S13: pin the picked photos to the recording that started at [session] (its points: the one recording or shown now,
     *  else its file). Called on the main thread. */
    fun pick(session: Long, uris: List<String>) {
        val d = dir ?: return
        val app = Out.app() ?: return
        if (uris.isEmpty()) return
        val ui = Out.ui()
        val here = ui.track.takeIf { ui.trackStart == session && it.size >= 2 }
        Out.set { it.copy(outing = it.outing.copy(pinning = uris.size, pinNote = null)) }
        pool.execute {
            val pts = here ?: try {
                File(app.filesDir, "tracks/$session.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty()
            } catch (_: Exception) { emptyList() }
            val a = TrackMath.anchors(pts)
            var pinned = 0
            var outside = 0
            var noTime = 0
            val add = ArrayList<PhotoPin>()
            for (u in uris.distinct().take(PinMath.MAX_PICK)) {
                val uri = Uri.parse(u)
                when (val r = PinMath.pin(session, u, OutingPhotos.takenAt(app, uri), pts, a)) {
                    is PinTry.Pinned -> { OutingPhotos.keep(app, uri); add += r.pin; pinned++ }
                    PinTry.Outside -> outside++
                    PinTry.NoTime -> noTime++
                }
            }
            pins = PinMath.add(pins, add)
            write(File(d, PINS), pins.map { it.line() })
            val all = pins
            val back = add.map { it.uri }.toSet()
            Out.set { it.copy(outing = it.outing.copy(pins = all, pinning = 0, pinNote = PinMath.note(pinned, outside, noTime), gone = it.outing.gone - back)) }
        }
    }

    fun unpin(session: Long, uri: String) {
        val d = dir ?: return
        val app = Out.app()
        pool.execute {
            pins = pins.filterNot { it.session == session && it.uri == uri }
            if (app != null && pins.none { it.uri == uri }) OutingPhotos.release(app, Uri.parse(uri))
            write(File(d, PINS), pins.map { it.line() })
            val all = pins
            Out.set { it.copy(outing = it.outing.copy(pins = all)) }
        }
    }

    /** Delete all data removed the folder: the photos' read access is given back too. */
    fun cleared() {
        val app = Out.app()
        pool.execute {
            val old = pins
            pins = emptyList()
            if (app != null) old.map { it.uri }.distinct().forEach { OutingPhotos.release(app, Uri.parse(it)) }
        }
    }

    private fun read(f: File): List<String> = try { if (f.exists()) f.zLines().filter { it.isNotBlank() } else emptyList() } catch (_: Exception) { emptyList() }

    private fun write(f: File, lines: List<String>) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, (lines.joinToString("") { it + "\n" }).toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}

object OutingPhotos {
    /** Thumbnails kept in memory, up to 16 MB (never written anywhere). */
    private val cache = object : LruCache<String, ImageBitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    /** The phone's own camera app, as if opened from the home screen (no result comes back, no permission needed); false =
     *  no camera app answered. */
    fun openCamera(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** The photo in the phone's own viewer; false = nothing opened it. */
    fun view(ctx: Context, uri: String): Boolean = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }

    /** When the photo was taken (epoch ms): the photo picker's "datetaken", else the photo's EXIF DateTimeOriginal (its own
     *  offset when it has one, else the phone's time zone); null = neither. */
    fun takenAt(ctx: Context, uri: Uri): Long? {
        try {
            ctx.contentResolver.query(uri, arrayOf("datetaken"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex("datetaken")
                    if (i >= 0 && !c.isNull(i)) c.getLong(i).takeIf { it > 0 }?.let { return it }
                }
            }
        } catch (_: Exception) {}
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { s ->
                val e = ExifInterface(s)
                PinMath.exifTime(e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), e.getAttribute("OffsetTimeOriginal"), ZoneId.systemDefault())
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Keep the read access across restarts when Android allows it for this link (the photo picker's links allow it). */
    fun keep(ctx: Context, uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }

    fun release(ctx: Context, uri: Uri) {
        try { ctx.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }

    /** A small picture of the photo, about [px] on a side (Android's thumbnail on 10+, else a sampled decode); null = none
     *  (no app context, as in a render) or not readable (then the photo is marked gone: "pick it again"). Off the main thread. */
    fun thumb(uri: String, px: Int): ImageBitmap? {
        val app = Out.app() ?: return null
        val key = "$uri@$px"
        cache.get(key)?.let { return it }
        val u = Uri.parse(uri)
        val bmp: Bitmap? = try {
            if (Build.VERSION.SDK_INT >= 29) app.contentResolver.loadThumbnail(u, Size(px, px), null) else sampled(app, u, px)
        } catch (_: Exception) {
            null
        }
        if (bmp == null) {
            Out.set { it.copy(outing = it.outing.copy(gone = it.outing.gone + uri)) }
            return null
        }
        val img = bmp.asImageBitmap()
        cache.put(key, img)
        return img
    }

    private fun sampled(ctx: Context, u: Uri, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val head = ctx.contentResolver.openInputStream(u) ?: return null
        head.use { BitmapFactory.decodeStream(it, null, o) } // bounds only: returns no bitmap
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= px) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        return ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o2) }
    }
}
