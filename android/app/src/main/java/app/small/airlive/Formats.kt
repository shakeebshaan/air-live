package app.small.airlive

import java.io.BufferedWriter
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/*
 * Air Live 4.14 fork C, the pure part (tested off the phone; the Android glue is FormatsAndroid.kt):
 * - Z6 export in open formats: your kept day totals and the band's heart rate by the minute as FHIR R4 (one Bundle, or
 *   NDJSON, the bulk data form, for long spans), Open mHealth data points (header + body) or CSV. One zip file each, with a
 *   README naming every code, unit and schema. Written day by day into the stream: a year never sits in memory.
 * - Z7 the masked digest file: one row a day made by the AI insights' own mask (AiMask: the same rounding, day offsets in
 *   place of dates, no places, names or notes), with Z8's never-send groups applied. The app sends neither file anywhere.
 * Files under filesDir/formats/ only (the last export's line; private, no backup).
 */

// ---------------------------------------------------------------- state and commands

/** Z6: the open formats. */
enum class OpenFmt(val key: String, val label: String, val words: String) {
    FHIR("fhir", "FHIR R4 Bundle", "One FHIR R4 Bundle (JSON): suits 30 days"),
    NDJSON("ndjson", "FHIR R4 NDJSON", "FHIR R4 resources one a line, the bulk data form: suits a year or more"),
    OMH("omh", "Open mHealth", "Open mHealth data points, each a header and a body"),
    CSV("csv", "CSV", "Two plain tables: a row a day, a row a minute"),
    ;

    companion object { fun of(key: String?): OpenFmt = entries.firstOrNull { it.key == key } ?: FHIR }
}

/** Z6: how far back an export reaches (complete days only: today joins once it is over). */
enum class OpenSpan(val key: String, val label: String, val days: Int?) {
    MONTH("30", "30 days", 30), YEAR("365", "A year", 365), ALL("all", "Everything", null);

    companion object { fun of(key: String?): OpenSpan = entries.firstOrNull { it.key == key } ?: MONTH }
}

/** The last export: when, what, the file's name, where it went, its size, and what it held. */
data class OpenLast(
    val at: Long, val fmt: OpenFmt, val span: OpenSpan, val name: String, val where: String, val bytes: Long,
    val days: Int, val minuteDays: Int, val minutes: Long,
) {
    fun line(): String = listOf(at, fmt.key, span.key, name, where, bytes, days, minuteDays, minutes).joinToString("|")

    companion object {
        fun parse(s: String?): OpenLast? {
            val p = s?.trim()?.split('|') ?: return null
            if (p.size < 9) return null
            return try {
                OpenLast(p[0].toLong(), OpenFmt.of(p[1]), OpenSpan.of(p[2]), p[3], p[4], p[5].toLong(), p[6].toInt(), p[7].toInt(), p[8].toLong())
            } catch (_: Exception) { null }
        }
    }
}

data class FormatsUi(
    val ready: Boolean = false,
    /** Z6: the export being written now (null = none) and how far: days written of all. */
    val running: OpenFmt? = null,
    val done: Int = 0,
    val all: Int = 0,
    val last: OpenLast? = null,
    val error: String? = null,
    /** Z7: the digest made for its screen (null = not made yet), its span in days, being made, why there is none. */
    val digest: String? = null,
    val digestDays: Int = 30,
    val digestBusy: Boolean = false,
    val digestMsg: String? = null,
)

sealed interface FormatsCmd {
    /** Delete all data removed filesDir/formats: drop the live state too. */
    data object Cleared : FormatsCmd
    /** Z6: write an export into Downloads > Air Live. */
    data class Export(val fmt: OpenFmt, val span: OpenSpan) : FormatsCmd
    /** Z6: write an export into the document Android's file picker made ([uri]). */
    data class ExportTo(val fmt: OpenFmt, val span: OpenSpan, val uri: String) : FormatsCmd
    /** Z7: make the digest of the last [days] days for its screen. */
    data class Digest(val days: Int) : FormatsCmd
    /** Z7: save the digest on screen into the document Android's file picker made. */
    data class DigestTo(val uri: String) : FormatsCmd
}

// ---------------------------------------------------------------- Z6: what an export reads

/** What an export reads: the kept day lines, and one day's band minutes at a time (never a whole span at once). */
interface OpenSource {
    /** Every kept day line (any order). */
    val days: List<DayRec>

    /** One local day's band minutes; null = none kept for it. */
    fun minutes(d: LocalDate): Minutes?
}

/** When the export is made, the phone's time zone, and the band's name (the device of every value the band measured). */
class OpenMeta(val now: Instant, val zone: ZoneId, val band: String = "Fitbit Air")

/** What an export held: days with a day line, days with minutes, minutes with a heart rate, and the file's size. */
data class OpenResult(val days: Int, val minuteDays: Int, val minutes: Long, val bytes: Long)

// ---------------------------------------------------------------- Z6: codes, units and schemas

/**
 * One day total as the open formats carry it.
 * [loinc] = a LOINC code, each taken from LOINC's public pages (https://loinc.org/<code>) and, for the vital signs, the
 * FHIR R4 vital signs profiles (https://hl7.org/fhir/R4/observation-vitalsigns.html); null = no LOINC code was checked for
 * the band's own measure, so FHIR carries Air Live's own code ([Fhir.OWN]) with its text. [ucum] = the UCUM unit
 * (https://ucum.org). [omh] = the Open mHealth schema (name, version) from the public schema library
 * (https://github.com/openmhealth/schemas, schema/omh/<name>-<version>.json); null = no schema there, so it is left out of
 * Open mHealth (the CSV has it). [band] = measured or estimated by the band (FHIR names the band as the device); false =
 * logged by you in the band's app.
 */
class OpenField(
    val key: String, val name: String, val csv: String, val loinc: List<Pair<String, String>>?, val own: String?,
    val unit: String, val ucum: String, val category: String?, val omh: Pair<String, String>?, val band: Boolean = true,
    val read: (DayRec) -> Double?,
)

object Fhir {
    const val LOINC = "http://loinc.org"
    const val UCUM = "http://unitsofmeasure.org"
    const val CATEGORY = "http://terminology.hl7.org/CodeSystem/observation-category"
    /** Air Live's own codes, for the band's measures with no LOINC code checked (each goes with its plain text). */
    const val OWN = "urn:airlive:codes"
    const val PATIENT = "wearer"
    const val DEVICE = "band"

    /** Heart rate, LOINC 8867-4 (https://loinc.org/8867-4; the FHIR R4 heart rate profile), UCUM "/min". */
    const val HEART_RATE = "8867-4"

    /** Sleep duration, LOINC 93832-4 (https://loinc.org/93832-4), in minutes asleep. */
    const val SLEEP = "93832-4"

    val FIELDS: List<OpenField> = listOf(
        // https://loinc.org/41950-7: Number of steps in 24 hour Measured; UCUM "/d" (per day)
        OpenField("steps", "Steps", "steps", listOf("41950-7" to "Number of steps in 24 hour Measured"), null, "steps/day", "/d", "activity", "step-count" to "1.0") { it.steps?.toDouble() },
        OpenField("distance", "Distance", "distance_km", null, "distance-day", "km", "km", "activity", null) { it.distM?.div(1000) },
        OpenField("kcal", "Calories burned (the band's estimate)", "calories_kcal", null, "calories-burned-day", "kcal", "kcal", "activity", "calories-burned" to "1.0") { it.kcal },
        // https://loinc.org/40443-4: Heart rate --resting
        OpenField("rest", "Resting heart rate", "resting_hr_bpm", listOf("40443-4" to "Heart rate --resting"), null, "beats/minute", "/min", "vital-signs", "heart-rate" to "1.0") { it.rest },
        // HRV: the band gives RMSSD; LOINC 80404-7 (https://loinc.org/80404-7) is the standard deviation of the R-R
        // intervals (SDNN), a different number, so it is not used: Air Live's own code with its text
        OpenField("hrv", "HRV, RMSSD (night)", "hrv_rmssd_ms", null, "hrv-rmssd", "ms", "ms", null, null) { it.hrv },
        // https://loinc.org/9279-1: Respiratory rate (FHIR R4 respiratory rate profile)
        OpenField("breath", "Breathing rate (night)", "breathing_per_min", listOf("9279-1" to "Respiratory rate"), null, "breaths/minute", "/min", "vital-signs", "respiratory-rate" to "1.0") { it.breath },
        // https://loinc.org/2708-6 and https://loinc.org/59408-5 (FHIR R4 oxygen saturation profile)
        OpenField("spo2", "SpO2 (night)", "spo2_pct", listOf("2708-6" to "Oxygen saturation in Arterial blood", "59408-5" to "Oxygen saturation in Arterial blood by Pulse oximetry"), null, "%", "%", "vital-signs", "oxygen-saturation" to "1.0") { it.spo2 },
        // a change against the band's own usual: kelvin, UCUM's unit for a temperature difference (1 K = a 1 °C change)
        OpenField("skin", "Skin temperature change from the band's usual", "skin_temp_change_c", null, "skin-temperature-change", "°C change", "K", null, null) { it.skin },
        OpenField("vo2", "VO2 max (the band's estimate)", "vo2_max_ml_kg_min", null, "vo2-max", "mL/kg/min", "mL/min/kg", null, null) { it.vo2 },
        // https://loinc.org/29463-7: Body weight (FHIR R4 body weight profile); weigh-ins are logged in the band's app, not measured by the band
        OpenField("weight", "Body weight (logged)", "weight_kg", listOf("29463-7" to "Body weight"), null, "kg", "kg", "vital-signs", "body-weight" to "1.0", band = false) { it.weight },
    )

    /** The night's stages, as components of the sleep duration (Air Live's own codes, minutes). */
    val STAGES: List<Pair<String, (Sleep) -> Int?>> = listOf("deep" to { s -> s.deep }, "light" to { s -> s.light }, "rem" to { s -> s.rem }, "awake" to { s -> s.awake })

    /** The worked-out numbers Air Live adds to a day line: left out of FHIR and Open mHealth, marked in the CSV. */
    val WORKED: List<Pair<String, String>> = listOf(
        "worn_h" to "time worn: hours with a heart rate reading",
        "avg_hr_bpm" to "average heart rate: the mean of the band's minutes with a reading",
        "stress_min" to "stress minutes: awake minutes with the heart 20+ bpm over resting while nothing moved",
    )
}

// ---------------------------------------------------------------- Z6: the export

object OpenExport {
    /** "2026-12-01T07:31:00+05:30": local time with the UTC offset at that moment (Z for UTC). */
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.US)

    fun time(t: ZonedDateTime): String = TIME.format(t)
    fun time(t: Instant, zone: ZoneId): String = TIME.format(t.atZone(zone))

    /** The file's name: airlive-fhir-30-days-2026-12-11-2031.zip. */
    fun name(fmt: OpenFmt, span: OpenSpan, now: Instant, zone: ZoneId): String =
        "airlive-${fmt.key}-" + (span.days?.let { "$it-days" } ?: "everything") + "-" + STAMP.format(now.atZone(zone)) + ".zip"

    /**
     * The days an export covers, oldest first: the [OpenSpan.days] complete days before [today] (today is still going), or
     * every day from the first kept one for everything; never before the first kept day. Empty when nothing is kept.
     */
    fun dates(span: OpenSpan, today: LocalDate, first: LocalDate?): List<LocalDate> {
        if (first == null) return emptyList()
        val end = today.minusDays(1)
        val from = span.days?.let { today.minusDays(it.toLong()) } ?: first
        val start = if (first.isAfter(from)) first else from
        if (start.isAfter(end)) return emptyList()
        return generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.toList()
    }

    /**
     * Writes [fmt] for [dates] from [src] into [out] (one zip), a day at a time; [progress] gets (days written, all).
     * [level] = the zip's compression (tests pass Deflater.NO_COMPRESSION to watch the bytes leave as they are written).
     */
    fun write(
        fmt: OpenFmt, src: OpenSource, dates: List<LocalDate>, meta: OpenMeta, out: OutputStream, progress: (Int, Int) -> Unit = { _, _ -> },
        level: Int = Deflater.DEFAULT_COMPRESSION,
    ): OpenResult {
        val counted = Counting(out)
        val byDate = src.days.associateBy { it.date }
        val tally = Tally()
        ZipOutputStream(counted).use { zip ->
            zip.setLevel(level)
            val w = BufferedWriter(OutputStreamWriter(Unclosed(zip), Charsets.UTF_8), 1 shl 16)
            fun entry(name: String, body: () -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                body()
                w.flush()
                zip.closeEntry()
            }
            entry("README.txt") { w.write(readme(fmt, dates, meta)) }
            when (fmt) {
                OpenFmt.FHIR -> entry("bundle.json") { FhirOut(meta, bundle = true).bundle(w, dates, byDate, src, tally, progress) }
                OpenFmt.NDJSON -> {
                    val f = FhirOut(meta, bundle = false)
                    entry("Patient.ndjson") { w.write(Json.write(f.patient())); w.write("\n") }
                    entry("Device.ndjson") { w.write(Json.write(f.device())); w.write("\n") }
                    entry("Observation.ndjson") { f.ndjson(w, dates, byDate, src, tally, progress) }
                }
                OpenFmt.OMH -> entry("data-points.json") { OmhOut(meta).write(w, dates, byDate, src, tally, progress) }
                OpenFmt.CSV -> {
                    entry("days.csv") { CsvOut(meta).days(w, dates, byDate, tally) }
                    entry("heart-rate-minutes.csv") { CsvOut(meta).minutes(w, dates, src, tally, progress) }
                }
            }
        }
        return OpenResult(tally.days, tally.minuteDays, tally.minutes, counted.count)
    }

    /** Counts while writing (each day counted once, whichever file holds it). */
    internal class Tally {
        var days = 0
        var minuteDays = 0
        var minutes = 0L
        private val seen = HashSet<LocalDate>()
        private val seenMin = HashSet<LocalDate>()
        fun day(d: LocalDate) { if (seen.add(d)) days++ }
        fun minuteDay(d: LocalDate, n: Int) { if (n > 0 && seenMin.add(d)) { minuteDays++; minutes += n } }
    }

    /** The minutes of [m] with a heart rate: index, mean, low, high, readings. */
    internal inline fun eachMinute(m: Minutes, f: (i: Int, bpm: Int, lo: Int, hi: Int, n: Int?) -> Unit) {
        for (i in 0 until m.size) {
            val hr = m.hr[i]
            if (hr <= 0) continue
            f(i, hr, m.lo?.get(i)?.takeIf { it in 1..hr } ?: hr, m.hi?.get(i)?.takeIf { it >= hr } ?: hr, m.n?.get(i))
        }
    }

    fun readme(fmt: OpenFmt, dates: List<LocalDate>, meta: OpenMeta): String {
        val b = StringBuilder()
        b.append("Air Live open-format export (").append(fmt.label).append("), made ").append(time(meta.now, meta.zone)).append(" on this phone.\n")
        b.append(if (dates.isEmpty()) "No complete days to export.\n" else "Days: ${dates.first()} to ${dates.last()} (${dates.size}), complete days only: today joins once it is over.\n")
        b.append("Times are local with the UTC offset at that moment (2026-12-01T07:31:00+05:30). Values are as the band gave them.\n")
        b.append("Heart rate by the minute is the mean of the band's readings in that minute (from Health Connect); a minute with no reading is left out.\n\n")
        when (fmt) {
            OpenFmt.FHIR, OpenFmt.NDJSON -> {
                b.append(if (fmt == OpenFmt.FHIR) "bundle.json: one FHIR R4 Bundle (type collection): the wearer (no name or details), the band, then each day's Observations.\n"
                else "Patient.ndjson, Device.ndjson, Observation.ndjson: FHIR R4 resources, one a line (the bulk data form).\n")
                b.append("Observation codes (LOINC) and units (UCUM):\n")
                b.append("  ${Fhir.HEART_RATE} Heart rate, /min: one Observation a minute (effectivePeriod the minute)\n")
                b.append("  ${Fhir.SLEEP} Sleep duration, min: minutes asleep in the main sleep that ended on the day, its stages as components\n")
                for (f in Fhir.FIELDS) {
                    val code = f.loinc?.joinToString(" + ") { it.first } ?: "${Fhir.OWN}#${f.own}"
                    b.append("  ").append(code).append(" ").append(f.name).append(", ").append(f.ucum)
                    b.append(if (f.band) "" else " (logged in the band's app: no device)").append("\n")
                }
                b.append("Codes under ${Fhir.OWN} are Air Live's own: the band's measures with no LOINC code checked (HRV is RMSSD, not the SDNN of LOINC 80404-7).\n")
                b.append("Values the band measured or estimated name the band as their device.\n")
            }
            OpenFmt.OMH -> {
                b.append("data-points.json: a list of Open mHealth data points, one a line, each a header (id, creation time, schema id, provenance) and a body.\n")
                b.append("Schemas (namespace omh):\n  heart-rate 1.0: each minute (descriptive_statistic average) and the day's resting heart rate (at rest)\n")
                b.append("  sleep-duration 1.0: minutes asleep in the main sleep that ended on the day\n")
                for (f in Fhir.FIELDS) f.omh?.takeIf { f.key != "rest" }?.let { (n, v) -> b.append("  $n $v: ${f.name}\n") }
                b.append("No Open mHealth schema, so only in the CSV: ").append(Fhir.FIELDS.filter { it.omh == null }.joinToString(", ") { it.name }).append(".\n")
            }
            OpenFmt.CSV -> {
                b.append("days.csv: a row a day (date, then each total; sleep_start / sleep_end are the main sleep's times).\n")
                b.append("heart-rate-minutes.csv: a row a minute with a reading: time, bpm (the minute's mean), low, high, readings in the minute.\n")
                b.append("Worked out by Air Live from the band's minutes (not measured by the band): ").append(Fhir.WORKED.joinToString("; ") { "${it.first} = ${it.second}" }).append(".\n")
            }
        }
        b.append("\nLeft out: Air Live's own scores and every number it works out")
        if (fmt != OpenFmt.CSV) b.append(" (time worn, average heart rate, stress minutes)")
        b.append(", places, routes, notes and names. The full private copy of everything is Export everything (H12).\n")
        return b.toString()
    }

    /** Counts the bytes that reach the destination (the zip's real size). */
    internal class Counting(private val out: OutputStream) : OutputStream() {
        @Volatile var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    /** The zip under the writer stays open when the writer is done with one entry. */
    private class Unclosed(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len) }
        override fun close() { flush() }
    }
}

// ---------------------------------------------------------------- Z6: FHIR R4

/** FHIR R4 resources for one export. [bundle] = inside a Bundle (references by urn:uuid), else NDJSON (Type/id). */
internal class FhirOut(private val meta: OpenMeta, private val bundle: Boolean) {
    private fun uuid(type: String, id: String): String = "urn:uuid:" + UUID.nameUUIDFromBytes("airlive/$type/$id".toByteArray(Charsets.UTF_8))
    private fun ref(type: String, id: String): J.Obj = jObj("reference" to jStr(if (bundle) uuid(type, id) else "$type/$id"))
    private val patientRef = ref("Patient", Fhir.PATIENT)
    private val deviceRef = ref("Device", Fhir.DEVICE)

    fun patient(): J.Obj = jObj("resourceType" to jStr("Patient"), "id" to jStr(Fhir.PATIENT),
        "text" to jObj("status" to jStr("generated"), "div" to jStr("<div xmlns=\"http://www.w3.org/1999/xhtml\">The wearer of the band (no name or details are exported)</div>")))

    fun device(): J.Obj = jObj("resourceType" to jStr("Device"), "id" to jStr(Fhir.DEVICE),
        "deviceName" to jArr(listOf(jObj("name" to jStr(meta.band), "type" to jStr("user-friendly-name")))),
        "type" to jObj("text" to jStr("Fitness band")))

    private fun category(c: String): J.Arr = jArr(listOf(jObj("coding" to jArr(listOf(jObj("system" to jStr(Fhir.CATEGORY), "code" to jStr(c),
        "display" to jStr(if (c == "vital-signs") "Vital Signs" else "Activity")))))))

    private fun quantity(v: Double, unit: String, ucum: String): J.Obj =
        jObj("value" to jNum(v), "unit" to jStr(unit), "system" to jStr(Fhir.UCUM), "code" to jStr(ucum))

    private fun period(a: ZonedDateTime, b: ZonedDateTime): J.Obj = jObj("start" to jStr(OpenExport.time(a)), "end" to jStr(OpenExport.time(b)))

    private fun obs(id: String, category: String?, code: J.Obj, from: ZonedDateTime, to: ZonedDateTime, band: Boolean): J.Obj {
        val o = jObj("resourceType" to jStr("Observation"), "id" to jStr(id), "status" to jStr("final"))
        if (category != null) o["category"] = category(category)
        o["code"] = code
        o["subject"] = patientRef
        o["effectivePeriod"] = period(from, to)
        if (band) o["device"] = deviceRef
        return o
    }

    private fun loinc(codes: List<Pair<String, String>>, text: String): J.Obj =
        jObj("coding" to jArr(codes.map { (c, d) -> jObj("system" to jStr(Fhir.LOINC), "code" to jStr(c), "display" to jStr(d)) }), "text" to jStr(text))

    private fun own(code: String, text: String): J.Obj =
        jObj("coding" to jArr(listOf(jObj("system" to jStr(Fhir.OWN), "code" to jStr(code), "display" to jStr(text)))), "text" to jStr(text))

    private val hrCode = loinc(listOf(Fhir.HEART_RATE to "Heart rate"), "Heart rate, the minute's mean")

    /** One day's Observations: its totals, its night, then a heart rate a minute. */
    fun day(d: LocalDate, rec: DayRec?, m: Minutes?, emit: (J.Obj) -> Unit, tally: OpenExport.Tally) {
        val start = d.atStartOfDay(meta.zone)
        val end = d.plusDays(1).atStartOfDay(meta.zone)
        if (rec != null) {
            var any = false
            for (f in Fhir.FIELDS) {
                val v = f.read(rec)?.takeIf { !it.isNaN() } ?: continue
                val code = f.loinc?.let { loinc(it, f.name) } ?: own(f.own!!, f.name)
                val o = obs("${f.key}-$d", f.category, code, start, end, f.band)
                o["valueQuantity"] = quantity(v, f.unit, f.ucum)
                emit(o); any = true
            }
            rec.night?.let { n ->
                val o = obs("sleep-$d", "activity", loinc(listOf(Fhir.SLEEP to "Sleep duration"), "Minutes asleep in the main sleep"),
                    n.start.atZone(meta.zone), n.end.atZone(meta.zone), true)
                o["valueQuantity"] = quantity(n.asleep.toDouble(), "min", "min")
                val comps = Fhir.STAGES.mapNotNull { (k, read) -> read(n)?.let { v -> jObj("code" to own("sleep-$k", "${k.replaceFirstChar { it.uppercase() }} sleep minutes"), "valueQuantity" to quantity(v.toDouble(), "min", "min")) } }
                if (comps.isNotEmpty()) o["component"] = jArr(comps)
                emit(o); any = true
            }
            if (any) tally.day(d)
        }
        if (m != null) {
            var n = 0
            OpenExport.eachMinute(m) { i, bpm, _, _, _ ->
                val a = start.plusMinutes(i.toLong())
                val o = obs("hr-$d-" + String.format(Locale.US, "%04d", i), "vital-signs", hrCode, a, a.plusMinutes(1), true)
                o["valueQuantity"] = quantity(bpm.toDouble(), "beats/minute", "/min")
                emit(o); n++
            }
            tally.minuteDay(d, n)
        }
    }

    /** The whole Bundle, an entry a line, written as it goes. */
    fun bundle(w: java.io.Writer, dates: List<LocalDate>, byDate: Map<LocalDate, DayRec>, src: OpenSource, tally: OpenExport.Tally, progress: (Int, Int) -> Unit) {
        val now = OpenExport.time(meta.now, meta.zone)
        w.write("{\"resourceType\":\"Bundle\",\"id\":\"airlive-export\",\"meta\":{\"lastUpdated\":\"$now\"},\"type\":\"collection\",\"timestamp\":\"$now\",\"entry\":[\n")
        var first = true
        fun emit(r: J.Obj) {
            if (!first) w.write(",\n")
            first = false
            val type = (r["resourceType"] as J.Str).v
            val id = (r["id"] as J.Str).v
            w.write(Json.write(jObj("fullUrl" to jStr(uuid(type, id)), "resource" to r)))
        }
        emit(patient()); emit(device())
        dates.forEachIndexed { k, d ->
            day(d, byDate[d], src.minutes(d), ::emit, tally)
            progress(k + 1, dates.size)
        }
        w.write("\n]}\n")
    }

    /** Observations one a line. */
    fun ndjson(w: java.io.Writer, dates: List<LocalDate>, byDate: Map<LocalDate, DayRec>, src: OpenSource, tally: OpenExport.Tally, progress: (Int, Int) -> Unit) {
        dates.forEachIndexed { k, d ->
            day(d, byDate[d], src.minutes(d), { r -> w.write(Json.write(r)); w.write("\n") }, tally)
            progress(k + 1, dates.size)
        }
    }
}

// ---------------------------------------------------------------- Z6: Open mHealth

/** Open mHealth data points: header (id, creation time, schema id, provenance) and body, a list written a point a line. */
internal class OmhOut(private val meta: OpenMeta) {
    private val created = OpenExport.time(meta.now, meta.zone)

    private fun point(schema: String, version: String, id: String, sensed: Boolean, body: J.Obj): J.Obj = jObj(
        "header" to jObj(
            "id" to jStr(UUID.nameUUIDFromBytes("airlive/omh/$schema/$id".toByteArray(Charsets.UTF_8)).toString()),
            "creation_date_time" to jStr(created),
            "schema_id" to jObj("namespace" to jStr("omh"), "name" to jStr(schema), "version" to jStr(version)),
            "acquisition_provenance" to jObj("source_name" to jStr(if (sensed) meta.band else "Logged in the band's app"), "modality" to jStr(if (sensed) "sensed" else "self-reported")),
        ),
        "body" to body,
    )

    private fun uv(v: Double, unit: String): J.Obj = jObj("value" to jNum(v), "unit" to jStr(unit))
    private fun interval(a: ZonedDateTime, b: ZonedDateTime): J.Obj =
        jObj("time_interval" to jObj("start_date_time" to jStr(OpenExport.time(a)), "end_date_time" to jStr(OpenExport.time(b))))

    /** A day's points (or none); [emit] writes each. */
    fun day(d: LocalDate, rec: DayRec?, m: Minutes?, emit: (J.Obj) -> Unit, tally: OpenExport.Tally) {
        val start = d.atStartOfDay(meta.zone)
        val end = d.plusDays(1).atStartOfDay(meta.zone)
        val frame = interval(start, end)
        if (rec != null) {
            var any = false
            rec.steps?.let { emit(point("step-count", "1.0", "$d", true, jObj("step_count" to jNum(it), "effective_time_frame" to frame))); any = true }
            rec.kcal?.let { emit(point("calories-burned", "1.0", "$d", true, jObj("kcal_burned" to uv(it, "kcal"), "effective_time_frame" to frame))); any = true }
            rec.rest?.let {
                emit(point("heart-rate", "1.0", "rest-$d", true, jObj("heart_rate" to uv(it, "beats/min"), "effective_time_frame" to frame,
                    "temporal_relationship_to_physical_activity" to jStr("at rest")))); any = true
            }
            rec.breath?.let { emit(point("respiratory-rate", "1.0", "$d", true, jObj("respiratory_rate" to uv(it, "breaths/min"), "effective_time_frame" to frame))); any = true }
            rec.spo2?.let { emit(point("oxygen-saturation", "1.0", "$d", true, jObj("oxygen_saturation" to uv(it, "%"), "effective_time_frame" to frame))); any = true }
            rec.weight?.let { emit(point("body-weight", "1.0", "$d", false, jObj("body_weight" to uv(it, "kg"), "effective_time_frame" to frame))); any = true }
            rec.night?.let { n ->
                emit(point("sleep-duration", "1.0", "$d", true, jObj("sleep_duration" to uv(n.asleep.toDouble(), "min"),
                    "effective_time_frame" to interval(n.start.atZone(meta.zone), n.end.atZone(meta.zone))))); any = true
            }
            if (any) tally.day(d)
        }
        if (m != null) {
            var n = 0
            OpenExport.eachMinute(m) { i, bpm, _, _, _ ->
                val a = start.plusMinutes(i.toLong())
                emit(point("heart-rate", "1.0", "$d-$i", true, jObj("heart_rate" to uv(bpm.toDouble(), "beats/min"),
                    "effective_time_frame" to interval(a, a.plusMinutes(1)), "descriptive_statistic" to jStr("average"))))
                n++
            }
            tally.minuteDay(d, n)
        }
    }

    fun write(w: java.io.Writer, dates: List<LocalDate>, byDate: Map<LocalDate, DayRec>, src: OpenSource, tally: OpenExport.Tally, progress: (Int, Int) -> Unit) {
        w.write("[\n")
        var first = true
        val emit: (J.Obj) -> Unit = { p ->
            if (!first) w.write(",\n")
            first = false
            w.write(Json.write(p))
        }
        dates.forEachIndexed { k, d ->
            day(d, byDate[d], src.minutes(d), emit, tally)
            progress(k + 1, dates.size)
        }
        w.write("\n]\n")
    }
}

// ---------------------------------------------------------------- Z6: CSV

internal class CsvOut(private val meta: OpenMeta) {
    companion object {
        val DAY_HEADER: List<String> = listOf("date") + Fhir.FIELDS.map { it.csv } +
            listOf("sleep_start", "sleep_end", "asleep_min", "deep_min", "light_min", "rem_min", "awake_min") + Fhir.WORKED.map { it.first }
        const val MINUTE_HEADER = "time,bpm,low,high,readings"
    }

    private fun n(v: Double?): String = v?.takeIf { !it.isNaN() }?.let { Json.num(it) } ?: ""

    fun days(w: java.io.Writer, dates: List<LocalDate>, byDate: Map<LocalDate, DayRec>, tally: OpenExport.Tally) {
        w.write(DAY_HEADER.joinToString(",")); w.write("\n")
        for (d in dates) {
            val r = byDate[d] ?: continue
            val night = r.night
            val cells = listOf(d.toString()) + Fhir.FIELDS.map { n(it.read(r)) } + listOf(
                night?.let { OpenExport.time(it.start, meta.zone) } ?: "", night?.let { OpenExport.time(it.end, meta.zone) } ?: "",
                night?.asleep?.toString() ?: "", night?.deep?.toString() ?: "", night?.light?.toString() ?: "", night?.rem?.toString() ?: "", night?.awake?.toString() ?: "",
                n(r.wear?.div(60.0)?.let { Json.round(it, 0.01) }), r.hrAvg?.toString() ?: "", r.stress?.toString() ?: "",
            )
            w.write(cells.joinToString(",")); w.write("\n")
            tally.day(d)
        }
    }

    fun minutes(w: java.io.Writer, dates: List<LocalDate>, src: OpenSource, tally: OpenExport.Tally, progress: (Int, Int) -> Unit) {
        w.write(MINUTE_HEADER); w.write("\n")
        dates.forEachIndexed { k, d ->
            val m = src.minutes(d)
            if (m != null) {
                val start = d.atStartOfDay(meta.zone)
                var c = 0
                OpenExport.eachMinute(m) { i, bpm, lo, hi, cnt ->
                    w.write(OpenExport.time(start.plusMinutes(i.toLong()))); w.write(",$bpm,$lo,$hi,${cnt?.toString() ?: ""}\n")
                    c++
                }
                tally.minuteDay(d, c)
            }
            progress(k + 1, dates.size)
        }
    }
}

// ---------------------------------------------------------------- Z7: the masked digest file

/**
 * Z7: one compact file, a row a day, made by the AI insights' own mask ([AiMask]: its fields, rounding steps, clock times
 * to 5 minutes, workout types and the weekly weight change), with day offsets in place of dates and Z8's never-send
 * groups ([off]) left out. Its first lines list the rounding rules ([AiMask.RULES]) and what is left out.
 */
object Digest {
    val SPANS: List<Int> = listOf(30, 90, 365)

    fun spanLabel(days: Int): String = if (days == 365) "A year" else "$days days"

    /** The file's name (no date in it either). */
    fun name(days: Int): String = "airlive-masked-digest-$days-days.csv"

    /** The columns for the groups kept out in [off] (each AiMask key, its own name). */
    fun columns(off: Set<String>): List<String> {
        fun ok(k: String) = AiGroups.allowed(k, off)
        val out = ArrayList<String>()
        out += "day"; out += "weekday"
        AiMask.DAY_FIELDS.filter { ok(it.key) }.forEach { out += it.key }
        AiMask.SCORE_FIELDS.filter { ok(it.first) }.forEach { out += it.first }
        if (ok(AiGroups.SLEEP_TIMES)) { out += "bed"; out += "wake" }
        if (ok(AiGroups.WORKOUTS)) { out += "workouts"; if (ok(AiGroups.WORKOUT_HR)) { out += "workout_avg_hr"; out += "workout_max_hr" } }
        if (ok(AiGroups.WEIGHT_CHANGE)) out += "weight_change"
        return out
    }

    /** The rule lines for [cols]: AiMask's own lines, those whose columns are in the file. */
    fun rules(cols: List<String>): List<String> = AiMask.RULES.filter { line ->
        val keys = line.substringBefore(':').split(',').map { it.trim() }
        keys.any { it in cols }
    }

    /** The digest of the last [days] days (day 0 = today so far). */
    fun build(i: AiInput, days: Int, off: Set<String> = emptySet()): String {
        val cols = columns(off)
        val byDate = i.days.associateBy { it.date }
        val sb = StringBuilder()
        sb.append("# Air Live masked digest: one row a day, masked by the same rules as the AI insights' requests (4.1b).\n")
        sb.append("# Made on this phone for you to paste into a tool you choose. Air Live itself sends nothing.\n")
        sb.append("# day: the offset from today (0 = today so far, -1 = yesterday), with its weekday. There are no calendar dates.\n")
        sb.append("# Rounding rules (column: what, unit, step):\n")
        for (r in rules(cols)) sb.append("# ").append(r).append('\n')
        sb.append("# Never in this file: ").append(AiMask.NEVER_LINE).append(".\n")
        val kept = AiGroups.named(off)
        sb.append("# Kept out by your never-send switches: ")
            .append(if (kept.isEmpty()) "none" else kept.joinToString("; ") { "${it.name} (${it.what.replaceFirstChar { c -> c.lowercase() }})" }).append(".\n")
        sb.append(cols.joinToString(",")).append('\n')
        val workoutsByDay = i.workouts.groupBy { it.start.atZone(i.zone).toLocalDate() }
        for (d in -(days - 1)..0) {
            val date = i.today.plusDays(d.toLong())
            val rec = byDate[date]
            val sc = i.scores[date]
            val ws = workoutsByDay[date].orEmpty().sortedBy { it.start }
            val row = cols.map { c ->
                when (c) {
                    "day" -> "$d"
                    "weekday" -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.UK)
                    "bed" -> rec?.night?.let { AiMask.clock(it.start, i.zone) } ?: ""
                    "wake" -> rec?.night?.let { AiMask.clock(it.end, i.zone) } ?: ""
                    "workouts" -> ws.joinToString("; ") { "${AiMask.workoutType(it)} ${AiMask.workoutMinutes(it)}" }
                    "workout_avg_hr" -> ws.joinToString("; ") { it.avgHr?.toString() ?: "" }.takeIf { ws.any { w -> w.avgHr != null } } ?: ""
                    "workout_max_hr" -> ws.joinToString("; ") { it.maxHr?.toString() ?: "" }.takeIf { ws.any { w -> w.maxHr != null } } ?: ""
                    "weight_change" -> if (d % 7 == 0) AiMask.weightChange(byDate, i.today, d / 7)?.let { Json.num(it) } ?: "" else ""
                    else -> {
                        val f = AiMask.DAY_FIELDS.firstOrNull { it.key == c }
                        val v = if (f != null) rec?.let { AiMask.masked(f, it) } else AiMask.maskedScore(c, sc?.get(c))
                        v?.let { Json.num(it) } ?: ""
                    }
                }
            }
            sb.append(row.joinToString(",")).append('\n')
        }
        return sb.toString()
    }

    /** The day rows of a digest (its lines after the comment lines and the column line). */
    fun rows(text: String): List<String> = text.lines().filter { it.isNotEmpty() && !it.startsWith("#") }.drop(1)
}

// ---------------------------------------------------------------- the trust layer and the privacy paragraph

object FormatsText {
    /** One privacy paragraph. */
    const val PRIVACY = "Open-format export, the masked digest and never-send switches (4.14): an open-format export (FHIR, Open " +
        "mHealth or CSV) is one zip file made on this phone from your kept day totals and the band's heart rate by the minute, " +
        "written only where you choose: Downloads > Air Live, or a place you pick in Android's file picker. Air Live keeps only " +
        "the last export's name, size and time, in the app's private storage, until you use Delete all history. The " +
        "masked digest is made in memory by the AI insights' own mask (rounded numbers, day offsets, no dates, places, names or " +
        "notes). Share hands it to the app you pick in Android's share sheet through the app's share folder, where only the " +
        "newest shared file stays; Save writes it to a file you pick. Air Live sends neither file " +
        "anywhere. Never-send switches and Approve each request only narrow what the AI insights may send to Groq: a request " +
        "waiting for your Send stays in memory and is dropped after 10 minutes."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Open formats: your kept days and the band's heart rate by the minute" to "a tool to export your days in FHIR, Open mHealth or CSV (no number of its own)",
        "Masked digest: one row a day" to "a file of your days masked by the AI insights' rules (no number of its own)",
    )
    val NUMS: List<Num> = emptyList()
}
