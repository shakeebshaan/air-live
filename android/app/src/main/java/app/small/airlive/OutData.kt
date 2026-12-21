package app.small.airlive

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/*
 * Air Live 4.3, fork DATA: H11 share cards (OutPoster.kt), H12 export everything, H19 write sessions back to Health
 * Connect, I5 NFC tag buttons. The pure parts (what a tag means, what goes into an export and how, what is written to
 * Health Connect and under which id) live here and are tested off the phone; the Android glue is OutDataAndroid.kt.
 * Nothing leaves the phone except a file the user shares or saves, Air Live's own records in Health Connect after the
 * user's yes, and a tag holding a link with no health data in it.
 */

// ---------------------------------------------------------------- state and commands

data class ExportUi(
    val running: Boolean = false,
    /** The last export: when, the file's name, how many files it held, its size, where it went. */
    val lastAt: Long? = null,
    val lastName: String? = null,
    val files: Int = 0,
    val bytes: Long = 0,
    val where: String? = null,
    /** Files left out of the last export (keys, the AI's files, the app's own settings and caches). */
    val skipped: Int = 0,
    val error: String? = null,
)

data class HcWriteUi(
    /** False = this phone has no Health Connect it can write to. */
    val available: Boolean = true,
    /** Mindfulness sessions need a newer Health Connect. */
    val mindful: Boolean = true,
    /** Null = not checked yet. */
    val granted: Boolean? = null,
    /** The route permission (the sessions are written without their route when it is off). */
    val route: Boolean = true,
    val recordings: Int = 0,
    val breaths: Int = 0,
    val lastAt: Long? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

data class NfcUi(
    /** Null = not known (renders); false = this phone has no NFC. */
    val has: Boolean? = null,
    val enabled: Boolean = true,
    /** Waiting for a tag to write this action on. */
    val writing: TagDo? = null,
    val ok: Boolean? = null,
    val result: String? = null,
)

data class DataOutUi(
    val export: ExportUi = ExportUi(),
    val hc: HcWriteUi = HcWriteUi(),
    val nfc: NfcUi = NfcUi(),
)

sealed interface DataOutCmd {
    data object ExportNow : DataOutCmd
    data class Night(val on: Boolean) : DataOutCmd
    data class HcOn(val on: Boolean) : DataOutCmd
    data object HcRemove : DataOutCmd
    data class NfcWrite(val what: TagDo) : DataOutCmd
    data object NfcCancel : DataOutCmd
    data class NfcResult(val ok: Boolean, val words: String) : DataOutCmd
    /** The screen checks the phone's NFC again (it may have been switched on in Settings). */
    data object NfcCheck : DataOutCmd
}

// ---------------------------------------------------------------- I5: what a tag starts

enum class TagDo(val key: String, val label: String, val line: String) {
    BEDTIME("bedtime", "Bedtime", "Starts the fall-asleep timer and opens Last night, where sleep sounds start"),
    WORKOUT("workout", "Workout", "Starts a recording: heart, GPS and splits"),
    FOCUS("focus", "Focus", "Starts a session tagged focus: your heart before, during and after"),
    BREATHE("breathe", "Breathing round", "Starts the 2-minute breathing coach"),
    MARK("mark", "Marker", "Puts a marker on today's heart graph at that minute"),
    ;

    /** The intent action the app is opened with (Outside.kt). */
    val action: String get() = when (this) {
        BEDTIME -> OutActions.BEDTIME
        WORKOUT -> OutActions.WORKOUT
        FOCUS -> OutActions.FOCUS
        BREATHE -> OutActions.BREATHE
        MARK -> OutActions.MARK
    }
}

/** I5: a tag holds one link, airlive://do/<what>; no health data. */
object TagUri {
    const val PREFIX = "airlive://do/"
    private val aliases = mapOf("record" to TagDo.WORKOUT, "run" to TagDo.WORKOUT, "sleep" to TagDo.BEDTIME, "breath" to TagDo.BREATHE, "marker" to TagDo.MARK)

    fun of(d: TagDo): String = PREFIX + d.key

    /** The action of "airlive://do/<what>" (any case, a trailing slash or query ignored); null for anything else. */
    fun parse(uri: String?): TagDo? {
        val u = uri?.trim() ?: return null
        if (!u.lowercase(Locale.US).startsWith(PREFIX)) return null
        val what = u.substring(PREFIX.length).substringBefore('?').substringBefore('#').trim('/').substringBefore('/').lowercase(Locale.US)
        if (what.isEmpty()) return null
        return TagDo.entries.firstOrNull { it.key == what } ?: aliases[what]
    }

    /** The action an outside intent names: one of [TagDo]'s actions, or a link. */
    fun ofAction(action: String?): TagDo? = TagDo.entries.firstOrNull { it.action == action }
}

// ---------------------------------------------------------------- H12: what goes into an export

enum class ExportAs { COPY, MINUTES, SECONDS, SKIP }

/** One file of the app's private folder: how it goes into the export, under which name, or why not. */
data class ExportItem(val rel: String, val how: ExportAs, val out: String? = null, val why: String? = null)

object ExportPlan {
    /** Data files kept at the top of the app's folder (and history/days.csv). */
    private val files = mapOf(
        "history/days.csv" to "days.csv",
        "places.csv" to "places.csv",
        "notes.csv" to "notes.csv",
        "daynotes/notes.csv" to "day-notes.csv",
        "lab.csv" to "heart-tests.csv",
        "recovery.csv" to "recovery.csv",
        "doing.csv" to "doing.csv",
        "phonesteps.csv" to "phone-steps.csv",
        "weather.csv" to "weather.csv",
        "towns.csv" to "towns.csv",
        "wifi.csv" to "wifi.csv",
        "wifilog.csv" to "wifi-places.csv",
    )

    /** Data folders: every text file in them goes in, under the export's own folder name. */
    private val dirs = listOf(
        "tracks/" to "recordings/",
        "trails/" to "trails/",
        "history/lanes/" to "heart-graph-lanes/",
        "livehrv/" to "live-hrv/",
        "burn/" to "fat-loss/",
        "phone/" to "phone/",
    )

    private val minuteFile = Regex("""history/min/(\d{4}-\d{2}-\d{2})\.bin""")
    private val secondFile = Regex("""liveheart/(\d{4}-\d{2}-\d{2})\.bin""")
    private val secretWords = listOf("key", "secret", "token", "password", "credential")
    private val secretExt = listOf(".pem", ".p12", ".jks", ".keystore", ".der", ".crt")

    /**
     * Round 7 C-173: the nightly export runs on Android 10 and newer only. Below it the zip of a night (Air Live off screen,
     * so no share sheet) could only land in the app's private folder, where no app and no file manager can reach it: it is
     * skipped, and Settings says so (Export now opens the share sheet there, 6.0 C-142).
     */
    const val NIGHT_MIN_SDK = 29
    fun nightOk(sdk: Int): Boolean = sdk >= NIGHT_MIN_SDK

    /** Where Export now puts the zip on [sdk], for the words before the first export (after it the export says where it went). */
    fun whereFirst(sdk: Int): String =
        if (sdk >= NIGHT_MIN_SDK) "Downloads > Air Live" else "the share sheet that opens: save it to Files or Drive there (Android 9 and older give apps no Downloads folder)"

    const val SECRET_WHY = "a key or the AI insights' files: never exported"
    const val OTHER_WHY = "not a data file (settings, caches, the app's own state)"

    /** True for anything that could be a secret: the AI insights' folder (the Groq key), any file named like a key. */
    fun secret(rel: String): Boolean {
        val r = rel.lowercase(Locale.US)
        val name = r.substringAfterLast('/')
        return r.startsWith("ai/") || secretWords.any { it in name } || secretExt.any { name.endsWith(it) }
    }

    fun item(rel: String): ExportItem {
        if (secret(rel)) return ExportItem(rel, ExportAs.SKIP, why = SECRET_WHY)
        minuteFile.matchEntire(rel)?.let { return ExportItem(rel, ExportAs.MINUTES, "heart-minutes/${it.groupValues[1]}.csv") }
        secondFile.matchEntire(rel)?.let { return ExportItem(rel, ExportAs.SECONDS, "live-heart/${it.groupValues[1]}.csv") }
        files[rel]?.let { return ExportItem(rel, ExportAs.COPY, it) }
        val name = rel.substringAfterLast('/')
        val text = !name.endsWith(".bin") && !name.endsWith(".tmp") && !name.startsWith(".")
        if (text) dirs.firstOrNull { (from, _) -> rel.startsWith(from) && rel.length > from.length }?.let { (from, to) ->
            return ExportItem(rel, ExportAs.COPY, to + rel.removePrefix(from))
        }
        return ExportItem(rel, ExportAs.SKIP, why = OTHER_WHY)
    }

    /** A header line for the app's own files that have none (the README names the rest). */
    fun header(rel: String): String? = when {
        rel == "tracks/index.csv" -> "start_ms,end_ms,metres,points"
        rel.startsWith("tracks/") && rel.endsWith(".csv") -> PT_HEADER
        rel.startsWith("trails/") && rel.endsWith(".csv") -> PT_HEADER
        rel == "notes.csv" -> "time_ms,kind,text"
        rel == "daynotes/notes.csv" -> "date,time_ms,text"
        rel == "lab.csv" -> "time_ms,test,value,detail"
        else -> null
    }

    const val PT_HEADER = "time_ms,lat,lon,accuracy_m,altitude_m,speed_mps,bpm"

    /** The export's file name at [now] in [zone]: airlive-export-2026-12-09-0310.zip. */
    fun name(now: Instant, zone: ZoneId): String =
        "airlive-export-" + DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.US).format(now.atZone(zone)) + ".zip"

    /** The export files to delete so the newest [keep] stay (names made by [name] only; newest = largest name). */
    fun prune(names: List<String>, keep: Int = KEEP): List<String> =
        names.filter { it.startsWith("airlive-export-") && it.endsWith(".zip") }.sortedDescending().drop(keep)

    const val KEEP = 7

    fun readme(now: Instant, zone: ZoneId, skipped: Int): String = """
        Air Live export, made ${DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.UK).format(now.atZone(zone))} on this phone.
        Everything Air Live keeps about you, as plain files. Times ending in _ms are milliseconds since 1 Jan 1970 (UTC).

        days.csv              one line a day: steps, distance, calories, resting heart rate, HRV, breathing, skin
                              temperature, SpO2, VO2 max, weight, the night's sleep (start;end;asleep;deep;light;rem;awake
                              in seconds and minutes), naps, wear, beats and more (the header names each column)
        heart-minutes/        your band's heart rate a minute at a time (from Health Connect): local time, mean, low,
                              high, readings in the minute, steps
        live-heart/           the heart rate Air Live received live from the band, a second at a time (local time, bpm)
        recordings/           each recording's GPS points with heart rate (CSV) and the same as GPX; index.csv lists them
        trails/               each day's trail (CSV, GPX), with .mode (what you were doing) and .hpa (air pressure)
        heart-graph-lanes/    what the heart graph's lanes keep per day (stages, calories per hour, floors, workouts)
        live-hrv/             beat-to-beat variability Air Live worked out from the live beats
        heart-tests.csv       every heart test result (test, value, detail)
        notes.csv             your notes on the heart graph
        day-notes.csv         your notes on days (the dots on the charts): date, when written, words
        places.csv, towns.csv, weather.csv, wifi.csv, wifi-places.csv, doing.csv, phone-steps.csv, recovery.csv, fat-loss/, phone/
                              places you named, towns looked up, the weather card's readings, Wi-Fi codes tied to your
                              places and when the phone was on each place's Wi-Fi (time, place number), what you
                              were doing, the phone's step counter, recovery tests, fat-loss taps, phone counts

        Left out: $skipped file${if (skipped == 1) "" else "s"} that are keys, the AI insights' files or the app's own settings and caches.
        Your Groq key and the band buzz keys are never in an export.
    """.trimIndent() + "\n"
}

data class ExportResult(val files: Int, val bytes: Long, val skipped: List<ExportItem>)

/** H12: writes the export zip from the app's private folder [root] into [out] (pure java.io: tested with a made-up folder). */
object ExportWriter {
    fun write(root: File, out: OutputStream, now: Instant, zone: ZoneId): ExportResult {
        val all = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path.replace('\\', '/') }.sorted().toList()
        val items = all.map { ExportPlan.item(it) }
        val skipped = items.filter { it.how == ExportAs.SKIP }
        var files = 0
        val counting = CountingStream(out)
        ZipOutputStream(counting).use { zip ->
            fun entry(name: String, body: (OutputStream) -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                body(zip)
                zip.closeEntry()
                files++
            }
            entry("README.txt") { it.write(ExportPlan.readme(now, zone, skipped.size).toByteArray()) }
            for (it in items) {
                val f = File(root, it.rel)
                val name = it.out ?: continue
                try {
                    when (it.how) {
                        ExportAs.COPY -> {
                            val head = ExportPlan.header(it.rel)
                            entry(name) { o -> if (head != null) o.write("$head\n".toByteArray()); SafeIo.input(f).use { i -> i.copyTo(o) } }
                            gpxOf(it.rel, f)?.let { (gname, text) -> entry(gname) { o -> o.write(text.toByteArray()) } }
                        }
                        ExportAs.MINUTES -> {
                            val d = LocalDate.parse(name.substringAfterLast('/').removeSuffix(".csv"))
                            val m = Minutes.read(f, d) ?: continue
                            entry(name) { o -> o.write(minutesCsv(m, zone).toByteArray()) }
                        }
                        ExportAs.SECONDS -> {
                            val d = LocalDate.parse(name.substringAfterLast('/').removeSuffix(".csv"))
                            entry(name) { o -> o.write(secondsCsv(d, SafeIo.bytes(f), zone).toByteArray()) }
                        }
                        ExportAs.SKIP -> {}
                    }
                } catch (_: Exception) {
                    // a file that cannot be read now (being written) is left for the next export
                }
            }
        }
        return ExportResult(files, counting.count, skipped)
    }

    /** A recording's or a trail's points as GPX beside its CSV. */
    private fun gpxOf(rel: String, f: File): Pair<String, String>? {
        val rec = rel.startsWith("tracks/") && rel != "tracks/index.csv" && rel.endsWith(".csv")
        val trail = rel.startsWith("trails/") && rel.endsWith(".csv")
        if (!rec && !trail) return null
        val pts = f.zLines().mapNotNull(Pt::parse)
        if (pts.size < 2) return null
        val base = rel.substringAfterLast('/').removeSuffix(".csv")
        return if (rec) "recordings/$base.gpx" to TrailMath.gpx(pts, "Air Live recording ${Instant.ofEpochMilli(pts.first().t)}")
        else "trails/$base.gpx" to TrailMath.gpx(pts, "Air Live trail $base")
    }

    private val minuteTime = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.US)
    private val secondTime = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    /** A day's band minutes: local time, mean, low, high, readings in the minute, steps (minutes with neither left out). */
    fun minutesCsv(m: Minutes, zone: ZoneId): String {
        val sb = StringBuilder("time,bpm,low,high,readings,steps\n")
        val start = m.date.atStartOfDay(zone)
        for (i in 0 until m.size) {
            val hr = m.hr[i]
            val st = m.steps[i]
            if (hr <= 0 && st <= 0) continue
            sb.append(minuteTime.format(start.plusMinutes(i.toLong()))).append(',')
            if (hr > 0) sb.append(hr).append(',').append(m.lo?.get(i) ?: hr).append(',').append(m.hi?.get(i) ?: hr) else sb.append(",,")
            sb.append(',').append(m.n?.get(i)?.takeIf { hr > 0 }?.toString() ?: "").append(',').append(st).append('\n')
        }
        return sb.toString()
    }

    /** A day's live seconds (one byte each, 0 = no reading): local time, bpm. */
    fun secondsCsv(d: LocalDate, secs: ByteArray, zone: ZoneId): String {
        val sb = StringBuilder("time,bpm\n")
        val start = d.atStartOfDay(zone)
        for (i in secs.indices) {
            val v = secs[i].toInt() and 0xFF
            if (v == 0) continue
            sb.append(secondTime.format(start.plusSeconds(i.toLong()))).append(',').append(v).append('\n')
        }
        return sb.toString()
    }

    private class CountingStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
        override fun close() = out.close()
    }
}

// ---------------------------------------------------------------- H19: what is written to Health Connect

enum class HcKind { EXERCISE, MINDFUL }

/** One session Air Live writes as its own Health Connect record (replaced, never duplicated, by its client id). */
data class HcItem(val id: String, val kind: HcKind, val start: Long, val end: Long, val type: Int, val title: String, val notes: String?, val route: List<Pt> = emptyList())

object HcPlan {
    // Health Connect's ExerciseSessionRecord types (the library's constants, kept here so the plan is tested off the phone)
    const val WALKING = 79
    const val RUNNING = 56
    const val BIKING = 8
    const val OTHER = 0
    const val BREATHING = 2 // MindfulnessSessionRecord.MINDFULNESS_SESSION_TYPE_BREATHING

    fun recordingId(start: Long) = "airlive.recording.$start"
    fun breathId(t: Long) = "airlive.breathing.$t"

    /**
     * A recording's type from what the phone saw you doing during it (the activity marks, time-weighted): walking,
     * running or cycling when one of them is the most of the moving time, else "other workout". Never from the speed.
     */
    fun exerciseType(marks: List<DoingMark>, start: Long, end: Long): Int {
        if (end <= start) return OTHER
        val sorted = marks.sortedBy { it.t }
        val time = HashMap<Doing, Long>()
        for ((i, m) in sorted.withIndex()) {
            val a = maxOf(m.t, start)
            val b = minOf(sorted.getOrNull(i + 1)?.t ?: end, end)
            if (b > a) time[m.what] = (time[m.what] ?: 0L) + (b - a)
        }
        val moving = time.filterKeys { it == Doing.WALK || it == Doing.RUN || it == Doing.BIKE }
        val top = moving.maxByOrNull { it.value } ?: return OTHER
        return when (top.key) { Doing.WALK -> WALKING; Doing.RUN -> RUNNING; else -> BIKING }
    }

    fun typeWords(type: Int): String = when (type) { WALKING -> "walk"; RUNNING -> "run"; BIKING -> "ride"; else -> "workout" }

    /** A breathing coach round: it ends at the result's time; its length is the seconds that had a band reading
     *  (from the result's detail, 30 to 120: the coach runs 2 minutes), so it is never written longer than it was. */
    fun breathSpan(r: LabResult): Pair<Long, Long> {
        val secs = Regex("""(\d+) s with a reading""").find(r.extra)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(30, 120) ?: 120
        return (r.t - secs * 1000L) to r.t
    }

    fun recording(m: SessionMeta, pts: List<Pt>, marks: List<DoingMark>): HcItem {
        val type = exerciseType(marks, m.start, m.end)
        val notes = String.format(Locale.US, "%.2f km recorded by Air Live with GPS and the band's heart rate", m.metres / 1000)
        return HcItem(recordingId(m.start), HcKind.EXERCISE, m.start, m.end, type, "Air Live ${typeWords(type)}", notes,
            pts.filter { it.t in m.start..m.end })
    }

    fun breath(r: LabResult): HcItem {
        val (a, b) = breathSpan(r)
        return HcItem(breathId(r.t), HcKind.MINDFUL, a, b, BREATHING, "Air Live breathing round", null)
    }

    /** What is still to write: recordings and breathing rounds whose id is not in [written] (newest last). */
    fun pending(sessions: List<SessionMeta>, breaths: List<LabResult>, written: Set<String>, mindful: Boolean): List<Pair<HcKind, Long>> =
        (sessions.filter { it.end > it.start && recordingId(it.start) !in written }.map { HcKind.EXERCISE to it.start } +
            if (mindful) breaths.filter { breathId(it.t) !in written }.map { HcKind.MINDFUL to it.t } else emptyList())
            .sortedBy { it.second }
}

// ---------------------------------------------------------------- the part

object DataOut : OutPart {
    private var app: Context? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastHcCheck = 0L
    private var hcRunning = false

    private fun ui(): DataOutUi = Out.state.data
    private fun put(f: (DataOutUi) -> DataOutUi) = Out.set { it.copy(data = f(it.data)) }

    override fun init(app: Context) {
        this.app = app
        val last = Out.pref("h12.last")?.split('|')
        val written = HcStore.load(app)
        put { d ->
            d.copy(
                export = if (last != null && last.size >= 5) d.export.copy(
                    lastAt = last[0].toLongOrNull(), lastName = last[1], files = last[2].toIntOrNull() ?: 0, bytes = last[3].toLongOrNull() ?: 0,
                    where = last[4], skipped = last.getOrNull(5)?.toIntOrNull() ?: 0,
                ) else d.export,
                hc = d.hc.copy(recordings = written.count { it.startsWith("airlive.recording.") }, breaths = written.count { it.startsWith("airlive.breathing.") }),
                nfc = NfcState.read(app, d.nfc),
            )
        }
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        if (!Out.on("h19.on") || hcRunning) return
        val t = SystemClock.elapsedRealtime()
        // every 30 s: check the grant and write what is new (a recording just saved, a breathing round just kept)
        if (t - lastHcCheck < 30_000L) return
        lastHcCheck = t
        hcSync(a, s)
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        val d = (c as? OutCmd.Data)?.c ?: return
        when (d) {
            DataOutCmd.ExportNow -> exportNow(a)
            is DataOutCmd.Night -> {
                Out.setPref("h12.night", if (d.on) "1" else null)
                ExportJob.schedule(a, d.on)
            }
            is DataOutCmd.HcOn -> {
                Out.setPref("h19.on", if (d.on) "1" else null)
                if (d.on) {
                    val w = HealthWriter(a)
                    if (!w.available()) { put { it.copy(hc = it.hc.copy(available = false)) }; return }
                    put { it.copy(hc = it.hc.copy(available = true, mindful = w.mindfulSupported())) }
                    Engine.get(a).hostAskHealth(w.permissions())
                    lastHcCheck = 0L
                }
            }
            DataOutCmd.HcRemove -> hcRemove(a)
            is DataOutCmd.NfcWrite -> put { it.copy(nfc = NfcState.read(a, it.nfc).copy(writing = d.what, ok = null, result = null)) }
            DataOutCmd.NfcCancel -> put { it.copy(nfc = it.nfc.copy(writing = null)) }
            is DataOutCmd.NfcResult -> put { it.copy(nfc = it.nfc.copy(writing = if (d.ok) null else it.nfc.writing, ok = d.ok, result = d.words)) }
            DataOutCmd.NfcCheck -> put { it.copy(nfc = NfcState.read(a, it.nfc)) }
        }
    }

    /**
     * I5 (and the fallback for the shortcuts' actions when no earlier part took them): an NFC tag or an outside action
     * starts its thing and opens its screen.
     */
    override fun open(app: Context, action: String?, data: Uri?): Boolean {
        val what = TagUri.parse(data?.toString()) ?: TagUri.ofAction(action) ?: if (action == OutActions.RECORD) TagDo.WORKOUT else null
        if (what == null && action != OutActions.SESSION) return false
        val e = Engine.get(app)
        if (what == null) {
            if (!e.ui.lab.running) e.lab(LabCmd.Start("session"))
            e.goScreen(1, "test:session")
            return true
        }
        when (what) {
            TagDo.BEDTIME -> {
                if (!e.ui.lab.running) e.lab(LabCmd.Start("asleep"))
                // round 6 C-147: the falling-asleep test's own screen (its refusal, e.g. band not linked, shows there)
                e.goScreen(1, "test:asleep")
            }
            TagDo.WORKOUT -> {
                if (!e.ui.recording) e.toggleRecord()
                e.goScreen(2, "record")
            }
            TagDo.FOCUS -> {
                if (!e.ui.lab.running) e.lab(LabCmd.Start("session", "focus"))
                e.goScreen(1, "test:session")
            }
            TagDo.BREATHE -> {
                if (!e.ui.lab.running) e.lab(LabCmd.Start("breathe"))
                e.goScreen(1, "test:breathe")
            }
            TagDo.MARK -> {
                e.note(NoteCmd.Put(HrNote(System.currentTimeMillis(), NoteKind.CUSTOM, "Marker")))
                e.goScreen(1, null)
            }
        }
        return true
    }

    // ---------------------------------------------------------------- H12

    /** Export now (the row's tap, or the nightly job with [night]); runs off the main thread. */
    fun exportNow(ctx: Context, night: Boolean = false) {
        if (ui().export.running) return
        put { it.copy(export = it.export.copy(running = true, error = null)) }
        io.launch { exportBlocking(ctx, night) }
    }

    /** The export itself (the job calls it on its own thread). */
    fun exportBlocking(ctx: Context, night: Boolean = false) {
        Out.ensure(ctx)
        put { it.copy(export = it.export.copy(running = true, error = null)) }
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val name = ExportPlan.name(now, zone)
        try {
            val (r, where) = ExportSink.write(ctx, name) { out -> ExportWriter.write(ctx.filesDir, out, now, zone) }
            ExportSink.prune(ctx)
            Out.setPref("h12.last", listOf(now.toEpochMilli(), name, r.files, r.bytes, where, r.skipped.size).joinToString("|"))
            put { it.copy(export = ExportUi(lastAt = now.toEpochMilli(), lastName = name, files = r.files, bytes = r.bytes, where = where, skipped = r.skipped.size)) }
        } catch (e: Exception) {
            put { it.copy(export = it.export.copy(running = false, error = (if (night) "Last night's export" else "The export") + " could not be saved: " + (e.message ?: e.javaClass.simpleName))) }
        }
    }

    // ---------------------------------------------------------------- H19

    private fun hcSync(a: Context, s: UiState) {
        hcRunning = true
        put { it.copy(hc = it.hc.copy(busy = true)) }
        val marks = s.marks
        val sessions = s.sessions
        val breaths = s.lab.results.filter { it.key == "lab.breath" }
        io.launch {
            val w = HealthWriter(a)
            try {
                if (!w.available()) { put { it.copy(hc = it.hc.copy(available = false, busy = false)) }; return@launch }
                val g = w.granted()
                val mindful = w.mindfulSupported()
                val ok = w.exercisePermission() in g
                val route = HealthWriter.ROUTE in g
                val mind = mindful && w.mindfulPermission() in g
                put { it.copy(hc = it.hc.copy(available = true, mindful = mindful, granted = ok, route = route)) }
                if (!ok) return@launch
                val written = HcStore.load(a)
                val todo = HcPlan.pending(sessions, breaths, written, mind)
                if (todo.isEmpty()) return@launch
                val items = todo.mapNotNull { (k, t) ->
                    when (k) {
                        HcKind.EXERCISE -> sessions.firstOrNull { it.start == t }?.let { m -> HcPlan.recording(m, if (route) HcStore.track(a, m) else emptyList(), marks) }
                        HcKind.MINDFUL -> breaths.firstOrNull { it.t == t }?.let { HcPlan.breath(it) }
                    }
                }
                w.write(items)
                val all = written + items.map { it.id }
                HcStore.save(a, all)
                put { it.copy(hc = it.hc.copy(recordings = all.count { i -> i.startsWith("airlive.recording.") }, breaths = all.count { i -> i.startsWith("airlive.breathing.") },
                    lastAt = System.currentTimeMillis(), error = null)) }
            } catch (e: Exception) {
                put { it.copy(hc = it.hc.copy(error = "Health Connect refused the write: " + (e.message ?: e.javaClass.simpleName))) }
            } finally {
                hcRunning = false
                put { it.copy(hc = it.hc.copy(busy = false)) }
            }
        }
    }

    private fun hcRemove(a: Context) {
        put { it.copy(hc = it.hc.copy(busy = true)) }
        io.launch {
            try {
                val ids = HcStore.load(a)
                HealthWriter(a).remove(ids)
                HcStore.save(a, emptySet())
                put { it.copy(hc = it.hc.copy(recordings = 0, breaths = 0, error = null)) }
            } catch (e: Exception) {
                put { it.copy(hc = it.hc.copy(error = "Health Connect refused to remove them: " + (e.message ?: e.javaClass.simpleName))) }
            } finally {
                put { it.copy(hc = it.hc.copy(busy = false)) }
            }
        }
    }
}

/** H19: the client ids Air Live has written (filesDir/outside/hc-written.txt), and a recording's points. */
object HcStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "outside/hc-written.txt")

    fun load(ctx: Context): Set<String> = try { file(ctx).takeIf { it.exists() }?.zLines()?.filter { it.isNotBlank() }?.toSet().orEmpty() } catch (_: Exception) { emptySet() }

    fun save(ctx: Context, ids: Set<String>) = try {
        file(ctx).apply { parentFile?.mkdirs() }.zWrite(ids.sorted().joinToString("") { "$it\n" })
    } catch (_: Exception) {}

    fun track(ctx: Context, m: SessionMeta): List<Pt> = try {
        File(ctx.filesDir, "tracks/${m.file}").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty()
    } catch (_: Exception) { emptyList() }
}
