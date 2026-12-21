package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

/*
 * 4.11 fork R, the Android side: reads blood pressure from Health Connect (any app that saved it: a cuff's own app; the read
 * has been asked since 1.5), works out the doctor sheet's active minutes and notes for a range, draws the sheet as one A4
 * PDF page (android.graphics.pdf, nothing added to the APK), keeps the newest 5 and opens Android's share sheet on your tap,
 * and posts the 7-day routine's reminders (07:00 and 21:00, inexact, only with its switch on). Nothing leaves the phone
 * unless you share a sheet.
 */
object RecordsWork {
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "records-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    const val CH = "bproutine"
    const val ACTION = "app.small.airlive.d45.records.bp"
    private const val CODE = 4111
    private const val NOTE_ID = 4111

    // ---------------------------------------------------------------- O11 from Health Connect

    /** Every blood pressure record of about the last 400 days, from any app, as readings named by that app. */
    fun readHc(app: Context) {
        pool.execute {
            val got: Pair<List<BpReading>?, Boolean> = try {
                runBlocking { read(app) }
            } catch (_: Exception) { null to true }
            Out.set { it.copy(records = it.records.copy(hcBp = got.first ?: it.records.hcBp, hcAllowed = got.second)) }
        }
    }

    private suspend fun read(app: Context): Pair<List<BpReading>?, Boolean> {
        if (HealthConnectClient.getSdkStatus(app, HealthReader.PROVIDER) != HealthConnectClient.SDK_AVAILABLE) return emptyList<BpReading>() to false
        val client = HealthConnectClient.getOrCreate(app)
        val granted = client.permissionController.getGrantedPermissions()
        if (HealthPermission.getReadPermission(BloodPressureRecord::class) !in granted) return emptyList<BpReading>() to false
        val now = Instant.now()
        val from = now.minusSeconds(400L * 86_400L)
        val out = ArrayList<BloodPressureRecord>()
        var token: String? = null
        do {
            val page = client.readRecords(ReadRecordsRequest(BloodPressureRecord::class, TimeRangeFilter.between(from, now), pageSize = 2000, pageToken = token))
            out += page.records
            token = page.pageToken
        } while (token != null && out.size < 20_000)
        val names = HashMap<String, String>()
        fun name(pkg: String): String = names.getOrPut(pkg) {
            try { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { "Health Connect" }
        }
        return out.filter { it.metadata.dataOrigin.packageName != app.packageName }.map { r ->
            BpReading(r.time.toEpochMilli(), r.systolic.inMillimetersOfMercury.roundToInt(), r.diastolic.inMillimetersOfMercury.roundToInt(), src = name(r.metadata.dataOrigin.packageName))
        }.sortedBy { it.t } to true
    }

    // ---------------------------------------------------------------- O12 the range's extras, the PDF

    /** Active minutes a day (as on the Activity tab, whole days worn 8 h or more, C-31) and the notes on the graph for [from]..[to]. */
    fun prepare(from: LocalDate, to: LocalDate) {
        pool.execute {
            val e = try { extra(from, to) } catch (_: Exception) { null } ?: return@execute
            Out.set { it.copy(records = it.records.copy(extra = e)) }
        }
    }

    private fun extra(from: LocalDate, to: LocalDate): SheetExtra? {
        val eng = Engine.peek() ?: return null
        val zones = Out.ui().zones
        val active = zones?.let { z -> Recs.activeMinutes(eng.minutesRange(from, to), z, LocalDate.now()) }
        val notes = eng.heartDays.notes().map { SheetNote(it.atMs, it.words) }
        return SheetExtra(from, to, active, notes, System.currentTimeMillis())
    }

    /** The sheets kept in [dir]/sheets, newest first. */
    fun sheets(dir: File): List<SheetFile> =
        File(dir, "sheets").listFiles()?.mapNotNull { Recs.parseSheetName(it.name) }?.sortedByDescending { it.at }.orEmpty()

    fun make(app: Context, dir: File, from: LocalDate, to: LocalDate) {
        if (Out.state.records.making) return
        Out.set { it.copy(records = it.records.copy(making = true, note = null)) }
        pool.execute {
            val note = try {
                val s = Out.ui()
                val zone = ZoneId.systemDefault()
                val ex = extra(from, to) ?: Out.state.records.extra?.takeIf { it.from == from && it.to == to }
                val days = Engine.peek()?.dayRecs() ?: s.insight?.year.orEmpty()
                val r = Out.state.records
                val sheet = Recs.sheet(
                    from, to, days, s.out.scale.weighIns.map { it.t to it.kg }, ex?.active, r.bp, r.labs, ex?.notes.orEmpty(), zone,
                )
                val bytes = draw(sheet, zone, System.currentTimeMillis())
                val at = System.currentTimeMillis()
                val name = Recs.sheetName(from, to, at)
                val d = File(dir, "sheets").apply { mkdirs() }
                val tmp = File(d, "$name.tmp")
                SafeIo.writeAtomic(File(d, name), bytes, tmp) // 5.2 B8: the doctor sheets through Z1
                sheets(dir).drop(Recs.KEEP_SHEETS).forEach { File(d, it.name).delete() }
                Engine.peek()?.shareFile(name, "application/pdf", bytes)
                "Made: one page, ${bytes.size / 1024 + 1} KB. Pick where to send it."
            } catch (e: Exception) {
                "Could not make the page: ${e.javaClass.simpleName}."
            }
            Out.set { it.copy(records = it.records.copy(making = false, note = note, made = sheets(dir))) }
        }
    }

    fun resend(dir: File, name: String) {
        pool.execute {
            val f = File(File(dir, "sheets"), name)
            val b = try { f.zBytes() } catch (_: Exception) { null } ?: return@execute
            Engine.peek()?.shareFile(name, "application/pdf", b)
        }
    }

    /** One A4 page (595 x 842 pt): the range, the number rows, regularity, blood pressure, blood tests, notes, the footer. */
    fun draw(sh: Sheet, zone: ZoneId, at: Long): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        drawPage(page.canvas, sh, zone, at)
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    /** The page's drawing, in points (595 x 842) on any canvas: the PDF's, or a render test's. */
    fun drawPage(c: Canvas, sh: Sheet, zone: ZoneId, at: Long) {
        val ink = Color.rgb(0x1A, 0x1C, 0x22)
        val soft = Color.rgb(0x5A, 0x60, 0x6E)
        fun p(size: Float, bold: Boolean = false, color: Int = ink) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color; typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val title = p(18f, true)
        val head = p(11.5f, true)
        val body = p(9.5f)
        val small = p(8f, color = soft)
        val rule = Paint().apply { color = Color.rgb(0xD5, 0xD8, 0xE0); strokeWidth = 0.7f }
        val left = 40f
        val right = 555f
        val bottom = 790f
        var y = 56f
        fun line(text: String, paint: Paint, x: Float = left, gap: Float = 14f): Boolean {
            if (y > bottom) return false
            c.drawText(fit(text, paint, right - x), x, y, paint)
            y += gap
            return true
        }
        line("Home numbers for a doctor", title, gap = 18f)
        line(Recs.rangeWords(sh.from, sh.to) + " · made " + Fmt.dayMonth(Instant.ofEpochMilli(at).atZone(zone).toLocalDate()) +
            " " + Instant.ofEpochMilli(at).atZone(zone).toLocalDate().year, small, gap = 20f)

        // the number rows as a table
        val cols = floatArrayOf(left, 200f, 285f, 355f, 425f, 480f)
        line("From the band and the phone", head, gap = 14f)
        listOf("Measure", "Average", "Lowest", "Highest", "Days", "Direction").forEachIndexed { i, w -> c.drawText(w, cols[i], y, small) }
        y += 5f; c.drawLine(left, y, right, y, rule); y += 12f
        for (r in sh.rows) {
            if (y > bottom) break
            c.drawText(fit(r.kind.label, body, cols[1] - cols[0] - 6f), cols[0], y, body)
            if (r.n == 0) {
                c.drawText(fit(r.why ?: "none in this range", small, right - cols[1]), cols[1], y, small)
            } else {
                c.drawText(r.kind.fmt(r.avg!!), cols[1], y, body)
                c.drawText(r.kind.fmt(r.low!!), cols[2], y, body)
                c.drawText(r.kind.fmt(r.high!!), cols[3], y, body)
                c.drawText("${r.n} ${r.kind.per}", cols[4], y, small)
                c.drawText(r.dir?.word ?: "too few", cols[5], y, if (r.dir == null) small else body)
            }
            y += 6f; c.drawLine(left, y, right, y, rule); y += 12f
        }
        line(sh.regular?.let { "Bed-time regularity: bed times spread ${Fmt.dur(it.bedSd)} (standard deviation) over ${it.nights} nights." }
            ?: "Bed-time regularity: needs 5 nights in this range.", body, gap = 20f)

        line("Blood pressure", head)
        val bp = sh.bp
        if (bp == null) line("No readings in this range.", small, gap = 20f)
        else line("Average ${bp.sys.roundToInt()}/${bp.dia.roundToInt()} mmHg from ${bp.n} readings · upper ${bp.sysLo}–${bp.sysHi} · lower ${bp.diaLo}–${bp.diaHi}. From a cuff (typed or its app).", body, gap = 20f)

        line("Blood tests", head)
        if (sh.labs.isEmpty()) line("None typed in this range.", small, gap = 20f)
        else {
            var shown = 0
            for (e in sh.labs) {
                val range = when {
                    e.low != null && e.high != null -> "report's range ${Recs.num(e.low)}–${Recs.num(e.high)}"
                    e.low != null -> "report's range from ${Recs.num(e.low)}"
                    e.high != null -> "report's range up to ${Recs.num(e.high)}"
                    else -> "no range on the report"
                }
                if (!line("${Fmt.dayMonth(e.date)} ${e.date.year} · ${e.name}: ${Recs.num(e.value)} ${e.unit} · $range" + (e.mark.words?.let { " · $it" } ?: ""), body)) break
                shown++
            }
            if (shown < sh.labs.size) line("+${sh.labs.size - shown} more in the app.", small)
            y += 6f
        }

        line("Your notes", head)
        if (sh.notes.isEmpty()) line("None in this range.", small)
        else {
            for (n in sh.notes) {
                val z = Instant.ofEpochMilli(n.t).atZone(zone)
                if (!line("${Fmt.dayMonth(z.toLocalDate())} ${Fmt.clock(z.toLocalTime())} · ${n.words}", body)) break
            }
            if (sh.notesMore > 0) line("+${sh.notesMore} older notes in the app.", small)
        }

        // footer
        c.drawLine(left, 800f, right, 800f, rule)
        c.drawText("Averages, lowest and highest day over the range; direction = the second half's average against the first half's " +
            "(steady within a small band per number).", left, 812f, small)
        c.drawText("Band numbers synced through Health Connect; blood pressure and blood tests as you typed or your cuff app saved them.", left, 823f, small)
        c.drawText("Made by Air Live on this phone. Home readings, not a medical record.", left, 834f, small)
    }

    /** Cuts [s] with an ellipsis to fit [w] points. */
    private fun fit(s: String, p: Paint, w: Float): String {
        if (p.measureText(s) <= w) return s
        var n = s.length
        while (n > 1 && p.measureText(s, 0, n) + p.measureText("…") > w) n--
        return s.substring(0, n).trimEnd() + "…"
    }

    // ---------------------------------------------------------------- O11 the routine's reminders

    private fun pi(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(ctx, CODE, Daily.intent(ctx, ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The next 07:00 or 21:00 while a routine runs and the switch is on (inexact: it may come a few minutes late). */
    fun arm(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            val start = Recs.running(Out.state.records.routines, LocalDate.now())
            val at = if (Out.on(Recs.REMIND_KEY)) Recs.nextRemind(start, System.currentTimeMillis(), ZoneId.systemDefault()) else null
            if (at == null) am.cancel(pi(ctx)) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        } catch (_: Exception) {}
    }

    fun alarm(app: Context, i: Intent): Boolean {
        if (i.action != ACTION) return false
        try { remind(app) } catch (_: Exception) {}
        arm(app)
        return true
    }

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun remind(ctx: Context) {
        if (!Out.on(Recs.REMIND_KEY) || !canPost(ctx) || OneADay.held(ctx, CH)) return
        if (Recs.running(Out.state.records.routines, LocalDate.now()) == null) return
        try {
            NotificationManagerCompat.from(ctx).createNotificationChannel(
                NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("Blood pressure routine")
                    .setDescription("While your 7-day routine runs: a reminder at 07:00 and 21:00").build(),
            )
        } catch (_: Exception) {}
        val text = "Time for your two readings, a minute apart, sitting with your arm resting at heart height."
        val open = PendingIntent.getActivity(ctx, CODE,
            Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(1, X411.ROUTE + "records/bp")))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle("Blood pressure routine").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(open).build()
        try { NotificationManagerCompat.from(ctx).notify(NOTE_ID, n) } catch (_: SecurityException) {}
    }
}
