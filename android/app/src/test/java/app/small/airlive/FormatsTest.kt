package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.zip.Deflater
import java.util.zip.ZipInputStream

/*
 * 4.14 Z6: the open-format export on made-up days: each format's structure (valid JSON, the required fields, LOINC codes,
 * UCUM units, Open mHealth schema ids, time zones), measured values naming the band, today and the worked-out numbers left
 * out, and a year written a day at a time (never a whole year in memory). No real person's values anywhere.
 */
class FormatsTest {
    private val zone: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)
    private val today = LocalDate.of(2026, 3, 18)
    private val now = today.atTime(9, 15).atZone(zone).toInstant()
    private val meta = OpenMeta(now, zone, "Arm band")

    private fun night(d: LocalDate, asleep: Int): Sleep {
        val s = d.minusDays(1).atTime(23, 10).atZone(zone).toInstant()
        return Sleep(s, s.plusSeconds((asleep + 25) * 60L), asleep, 80, asleep - 80 - 95, 95, 25)
    }

    private fun day(d: LocalDate, k: Int) = DayRec(
        d, steps = 8000 + k * 10, distM = 6100.0 + k, kcal = 2200.0 + k, rest = 58.0 + k % 3, hrv = 42.0 + k % 5, breath = 14.2,
        skin = -0.1, spo2 = 96.0, vo2 = 44.0, weight = if (k % 7 == 0) 80.4 else null, night = night(d, 420 + k % 30),
        wear = 800, stress = 21, hrAvg = 71,
    )

    /** Made-up days and their minutes ([worn] minutes with a heart rate from 07:00); logs when each day's minutes were read. */
    private class Src(val list: List<DayRec>, val worn: Int, val zone: ZoneId) : OpenSource {
        override val days: List<DayRec> get() = list
        var count: () -> Long = { 0L }
        val asked = ArrayList<Pair<LocalDate, Long>>()
        private val have = list.map { it.date }.toSet()
        override fun minutes(d: LocalDate): Minutes? {
            asked += d to count()
            if (d !in have || worn == 0) return null
            val n = Minutes.minutesIn(d, zone)
            val hr = IntArray(n); val st = IntArray(n); val lo = IntArray(n); val hi = IntArray(n); val c = IntArray(n)
            for (i in 0 until worn) { val m = 420 + i; hr[m] = 60 + i % 40; lo[m] = hr[m] - 2; hi[m] = hr[m] + 3; c[m] = 4; st[m] = 10 }
            return Minutes(d, hr, st, lo, hi, c)
        }
    }

    /** [n] days before today (today itself too when [withToday]). */
    private fun src(n: Int, worn: Int = 30, withToday: Boolean = false): Src {
        val l = (n downTo 1).mapIndexed { k, b -> day(today.minusDays(b.toLong()), k) } + if (withToday) listOf(day(today, 99)) else emptyList()
        return Src(l, worn, zone)
    }

    private fun export(fmt: OpenFmt, s: OpenSource, span: OpenSpan = OpenSpan.MONTH): Pair<Map<String, String>, OpenResult> {
        val out = ByteArrayOutputStream()
        val dates = OpenExport.dates(span, today, s.days.minOfOrNull { it.date })
        val r = OpenExport.write(fmt, s, dates, meta, out)
        assertEquals(out.size().toLong(), r.bytes)
        return unzip(out.toByteArray()) to r
    }

    private fun unzip(b: ByteArray): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(b)).use { z ->
            while (true) { val e = z.nextEntry ?: break; m[e.name] = z.readBytes().toString(Charsets.UTF_8) }
        }
        return m
    }

    private fun obj(v: J?): J.Obj = v as J.Obj
    private fun str(o: J.Obj, vararg path: String): String? {
        var cur: J? = o
        for (p in path) cur = (cur as? J.Obj)?.get(p)
        return (cur as? J.Str)?.v
    }

    private fun coding(o: J.Obj): List<Pair<String, String>> =
        o.obj("code")!!.arr("coding")!!.l.map { val c = it as J.Obj; c.str("system")!! to c.str("code")!! }

    /** A time with its UTC offset (parses as one), never a bare local time. */
    private fun assertZoned(t: String?) {
        assertNotNull(t)
        assertTrue(t!!, t.endsWith("+05:30"))
        OffsetDateTime.parse(t)
    }

    // ------------------------------------------------------------ the span

    @Test fun spansAreCompleteDaysUpToYesterday() {
        val first = today.minusDays(800)
        val m = OpenExport.dates(OpenSpan.MONTH, today, first)
        assertEquals(30, m.size); assertEquals(today.minusDays(30), m.first()); assertEquals(today.minusDays(1), m.last())
        assertEquals(365, OpenExport.dates(OpenSpan.YEAR, today, first).size)
        val all = OpenExport.dates(OpenSpan.ALL, today, first)
        assertEquals(800, all.size); assertEquals(first, all.first())
        assertTrue(OpenExport.dates(OpenSpan.ALL, today, null).isEmpty())
        assertTrue(OpenExport.dates(OpenSpan.ALL, today, today).isEmpty()) // only today kept: nothing complete yet
        assertEquals("airlive-fhir-30-days-2026-03-18-0915.zip", OpenExport.name(OpenFmt.FHIR, OpenSpan.MONTH, now, zone))
        assertEquals("airlive-ndjson-everything-2026-03-18-0915.zip", OpenExport.name(OpenFmt.NDJSON, OpenSpan.ALL, now, zone))
    }

    // ------------------------------------------------------------ FHIR R4 Bundle

    @Test fun fhirBundleIsValidJsonWithCodesUnitsAndZones() {
        val (files, r) = export(OpenFmt.FHIR, src(3))
        assertEquals(setOf("README.txt", "bundle.json"), files.keys)
        val b = Json.parse(files.getValue("bundle.json")) as J.Obj
        assertEquals("Bundle", b.str("resourceType")); assertEquals("collection", b.str("type"))
        assertZoned(b.str("timestamp"))
        val entries = b.arr("entry")!!.l.map { obj(it) }
        val urls = entries.map { it.str("fullUrl")!! }
        assertTrue(urls.all { it.matches(Regex("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) })
        assertEquals(urls.size, urls.toSet().size)
        val res = entries.map { obj(it["resource"]) }
        assertEquals("Patient", res[0].str("resourceType")); assertEquals("Device", res[1].str("resourceType"))
        // the wearer carries no name or details
        assertNull(res[0]["name"]); assertNull(res[0]["birthDate"]); assertNull(res[0]["gender"])
        val patientUrl = urls[0]; val deviceUrl = urls[1]
        assertEquals("Arm band", str(obj(res[1].arr("deviceName")!!.l[0]), "name"))
        val obs = res.drop(2)
        assertTrue(obs.all { it.str("resourceType") == "Observation" && it.str("status") == "final" })
        assertTrue(obs.all { str(it, "subject", "reference") == patientUrl })
        // every Observation has a code, a period with offsets, and a UCUM quantity
        for (o in obs) {
            assertTrue(coding(o).isNotEmpty())
            assertZoned(str(o, "effectivePeriod", "start")); assertZoned(str(o, "effectivePeriod", "end"))
            val q = o.obj("valueQuantity")!!
            assertEquals(Fhir.UCUM, q.str("system")); assertNotNull(q.str("code")); assertNotNull(q.num("value"))
        }
        fun byCode(c: String) = obs.filter { o -> coding(o).any { it.second == c } }
        // the codes from the public LOINC pages, with their UCUM units
        val steps = byCode("41950-7"); assertEquals(3, steps.size)
        assertEquals(Fhir.LOINC to "41950-7", coding(steps[0])[0]); assertEquals("/d", str(steps[0], "valueQuantity", "code"))
        assertEquals(8000.0, steps[0].obj("valueQuantity")!!.num("value")!!, 0.0)
        assertEquals("/min", str(byCode("40443-4")[0], "valueQuantity", "code"))
        assertEquals("/min", str(byCode("9279-1")[0], "valueQuantity", "code"))
        assertEquals("%", str(byCode("59408-5")[0], "valueQuantity", "code"))
        assertEquals(listOf("2708-6", "59408-5"), coding(byCode("59408-5")[0]).map { it.second })
        assertEquals("kg", str(byCode("29463-7")[0], "valueQuantity", "code"))
        val sleep = byCode(Fhir.SLEEP); assertEquals(3, sleep.size)
        assertEquals("min", str(sleep[0], "valueQuantity", "code"))
        assertEquals(4, sleep[0].arr("component")!!.l.size)
        // the night's own times, not the day's
        assertEquals(OpenExport.time(src(3).list[0].night!!.start, zone), str(sleep[0], "effectivePeriod", "start"))
        // HRV is RMSSD: Air Live's own code, never LOINC 80404-7 (SDNN)
        assertTrue(byCode("80404-7").isEmpty())
        val hrv = byCode("hrv-rmssd"); assertEquals(Fhir.OWN, coding(hrv[0])[0].first); assertEquals("ms", str(hrv[0], "valueQuantity", "code"))
        // heart rate by the minute: one Observation a minute, 8867-4, a minute long, vital signs
        val hr = byCode(Fhir.HEART_RATE)
        assertEquals(3 * 30, hr.size)
        val a = OffsetDateTime.parse(str(hr[0], "effectivePeriod", "start")); val e = OffsetDateTime.parse(str(hr[0], "effectivePeriod", "end"))
        assertEquals(Duration.ofMinutes(1), Duration.between(a, e))
        assertEquals(7, a.hour); assertEquals(0, a.minute)
        assertEquals("/min", str(hr[0], "valueQuantity", "code")); assertEquals(60.0, hr[0].obj("valueQuantity")!!.num("value")!!, 0.0)
        assertEquals("vital-signs", str(obj(obj(hr[0].arr("category")!!.l[0]).arr("coding")!!.l[0]), "code"))
        // measured values name the band; weight (logged by you) does not
        for (o in obs) {
            val isWeight = coding(o).any { it.second == "29463-7" }
            assertEquals(coding(o).toString(), if (isWeight) null else deviceUrl, str(o, "device", "reference"))
        }
        assertEquals(OpenResult(3, 3, 90, r.bytes), r)
        // ids are unique
        val ids = obs.map { it.str("id")!! }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { it.matches(Regex("[A-Za-z0-9\\-.]{1,64}")) })
    }

    @Test fun workedOutNumbersAndTodayAreLeftOut() {
        val (files, _) = export(OpenFmt.FHIR, src(3, withToday = true))
        val text = files.getValue("bundle.json")
        assertFalse(text.contains("-$today")) // no Observation of today (still going)
        val obs = (Json.parse(text) as J.Obj).arr("entry")!!.l.map { obj(obj(it)["resource"]) }.drop(2)
        assertTrue(obs.none { str(it, "effectivePeriod", "start")!!.startsWith(today.toString()) })
        // time worn, average heart rate and stress minutes are Air Live's own: not in FHIR
        for (w in listOf("worn", "Average heart rate", "stress", "Stress")) assertFalse(w, text.contains(w))
        val omh = export(OpenFmt.OMH, src(3, withToday = true)).first.getValue("data-points.json")
        val pts = (Json.parse(omh) as J.Arr).l.map { obj(it) }
        assertTrue(pts.none { str(it, "body", "effective_time_frame", "time_interval", "start_date_time")!!.startsWith(today.toString()) })
        for (w in listOf("worn", "stress")) assertFalse(w, omh.contains(w))
        // the CSV keeps them, marked as worked out
        val csv = export(OpenFmt.CSV, src(3)).first
        assertTrue(csv.getValue("README.txt").contains("Worked out by Air Live"))
        assertTrue(csv.getValue("days.csv").lines()[0].endsWith("worn_h,avg_hr_bpm,stress_min"))
    }

    // ------------------------------------------------------------ FHIR R4 NDJSON

    @Test fun ndjsonIsOneResourceALineInFilesByType() {
        val (files, r) = export(OpenFmt.NDJSON, src(4))
        assertEquals(listOf("README.txt", "Patient.ndjson", "Device.ndjson", "Observation.ndjson"), files.keys.toList())
        for ((name, text) in files) {
            if (!name.endsWith(".ndjson")) continue
            val lines = text.trimEnd('\n').split('\n')
            val type = name.removeSuffix(".ndjson")
            for (l in lines) {
                assertFalse(l.contains('\n'))
                val o = Json.parse(l) as J.Obj
                assertEquals(type, o.str("resourceType"))
                assertNotNull(o.str("id"))
            }
            if (type != "Observation") assertEquals(1, lines.size)
        }
        val obs = files.getValue("Observation.ndjson").trimEnd('\n').split('\n').map { Json.parse(it) as J.Obj }
        assertTrue(obs.all { str(it, "subject", "reference") == "Patient/${Fhir.PATIENT}" })
        assertTrue(obs.filter { o -> coding(o).none { it.second == "29463-7" } }.all { str(it, "device", "reference") == "Device/${Fhir.DEVICE}" })
        assertEquals(4 * 30, obs.count { o -> coding(o).any { it.second == Fhir.HEART_RATE } })
        assertEquals(4, r.days); assertEquals(120L, r.minutes)
    }

    // ------------------------------------------------------------ Open mHealth

    @Test fun openMHealthDataPointsHaveHeaderAndBody() {
        val (files, _) = export(OpenFmt.OMH, src(2))
        val pts = (Json.parse(files.getValue("data-points.json")) as J.Arr).l.map { obj(it) }
        val names = HashMap<String, Int>()
        val ids = HashSet<String>()
        for (p in pts) {
            val h = p.obj("header")!!
            assertTrue(ids.add(h.str("id")!!))
            assertTrue(h.str("id")!!.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
            assertZoned(h.str("creation_date_time"))
            val sid = h.obj("schema_id")!!
            assertEquals("omh", sid.str("namespace")); assertEquals("1.0", sid.str("version"))
            names.merge(sid.str("name")!!, 1, Int::plus)
            assertNotNull(h.obj("acquisition_provenance")!!.str("modality"))
            val body = p.obj("body")!!
            val tf = body.obj("effective_time_frame")!!.obj("time_interval")!!
            assertZoned(tf.str("start_date_time")); assertZoned(tf.str("end_date_time"))
        }
        assertEquals(mapOf("heart-rate" to 2 * 30 + 2, "step-count" to 2, "calories-burned" to 2, "respiratory-rate" to 2, "oxygen-saturation" to 2,
            "body-weight" to 1, "sleep-duration" to 2), names)
        fun first(n: String) = pts.first { str(it, "header", "schema_id", "name") == n }.obj("body")!!
        assertEquals("beats/min", str(first("heart-rate"), "heart_rate", "unit"))
        assertEquals("at rest", first("heart-rate").str("temporal_relationship_to_physical_activity"))
        assertEquals(8000.0, first("step-count").num("step_count")!!, 0.0)
        assertEquals("min", str(first("sleep-duration"), "sleep_duration", "unit"))
        assertEquals("kcal", str(first("calories-burned"), "kcal_burned", "unit"))
        assertEquals("kg", str(first("body-weight"), "body_weight", "unit"))
        val minute = pts.first { it.obj("body")!!.str("descriptive_statistic") == "average" }
        assertEquals("sensed", str(minute, "header", "acquisition_provenance", "modality"))
        assertEquals("Arm band", str(minute, "header", "acquisition_provenance", "source_name"))
        val weight = pts.first { str(it, "header", "schema_id", "name") == "body-weight" }
        assertEquals("self-reported", str(weight, "header", "acquisition_provenance", "modality"))
        // one point a line inside the list
        assertTrue(files.getValue("data-points.json").lines().drop(1).dropLast(2).all { it.startsWith("{\"header\"") })
    }

    // ------------------------------------------------------------ CSV

    @Test fun csvHasADayTableAndAMinuteTable() {
        val (files, r) = export(OpenFmt.CSV, src(3, worn = 5))
        assertEquals(listOf("README.txt", "days.csv", "heart-rate-minutes.csv"), files.keys.toList())
        val days = files.getValue("days.csv").trimEnd('\n').split('\n')
        assertEquals(CsvOut.DAY_HEADER.joinToString(","), days[0])
        assertEquals(4, days.size)
        val row = days[1].split(',')
        assertEquals(CsvOut.DAY_HEADER.size, row.size)
        val col = CsvOut.DAY_HEADER.withIndex().associate { it.value to it.index }
        assertEquals(today.minusDays(3).toString(), row[col.getValue("date")])
        assertEquals("8000", row[col.getValue("steps")]); assertEquals("6.1", row[col.getValue("distance_km")])
        assertEquals("58", row[col.getValue("resting_hr_bpm")]); assertEquals("80.4", row[col.getValue("weight_kg")])
        assertZoned(row[col.getValue("sleep_start")]); assertEquals("420", row[col.getValue("asleep_min")])
        assertEquals("13.33", row[col.getValue("worn_h")])
        val mins = files.getValue("heart-rate-minutes.csv").trimEnd('\n').split('\n')
        assertEquals(CsvOut.MINUTE_HEADER, mins[0])
        assertEquals(1 + 3 * 5, mins.size)
        val m = mins[1].split(',')
        assertEquals(listOf("60", "58", "63", "4"), m.drop(1))
        assertEquals(OpenExport.time(today.minusDays(3).atTime(7, 0).atZone(zone)), m[0])
        assertEquals(15L, r.minutes)
    }

    @Test fun utcTimesEndInZ() {
        val utc = OpenMeta(now, ZoneOffset.UTC, "Arm band")
        assertEquals("2026-03-18T03:45:00Z", OpenExport.time(now, utc.zone))
    }

    // ------------------------------------------------------------ big spans: streamed a day at a time

    @Test fun aYearIsWrittenADayAtATimeNeverHeldWhole() {
        for (fmt in OpenFmt.entries) {
            val s = src(365, worn = 120)
            var bytes = 0L
            val sink = object : OutputStream() {
                override fun write(b: Int) { bytes++ }
                override fun write(b: ByteArray, off: Int, len: Int) { bytes += len }
            }
            s.count = { bytes }
            val dates = OpenExport.dates(OpenSpan.YEAR, today, s.days.minOf { it.date })
            var calls = 0
            // stored, not compressed: the bytes leave as they are written (a compressor would hold a block back)
            val r = OpenExport.write(fmt, s, dates, meta, sink, { k, n -> calls++; assertTrue(k <= n) }, Deflater.NO_COMPRESSION)
            assertEquals(365, calls)
            assertEquals(365, s.asked.size)
            assertEquals(365, r.minuteDays); assertEquals(365L * 120, r.minutes)
            // each day's minutes are read only after the days before them have reached the file
            val counts = s.asked.map { it.second }
            assertTrue(fmt.name, counts.zipWithNext().all { (x, y) -> y >= x })
            // the count grows along the year (a file held whole and written at the end would show one or two)
            assertTrue("${fmt.name}: ${counts.toSet().size} distinct", counts.toSet().size >= 12)
            assertTrue("${fmt.name}: ${counts.last()} of ${r.bytes} out before the last day was read", counts.last() >= r.bytes * 0.8)
            assertEquals(bytes, r.bytes)
        }
    }

    @Test fun nothingKeptGivesAValidEmptyFile() {
        val s = Src(emptyList(), 0, zone)
        val (files, r) = export(OpenFmt.FHIR, s)
        val b = Json.parse(files.getValue("bundle.json")) as J.Obj
        assertEquals(2, b.arr("entry")!!.l.size) // the wearer and the band only
        assertEquals(0, r.days)
        assertTrue(files.getValue("README.txt").contains("No complete days"))
        val omh = Json.parse(export(OpenFmt.OMH, s).first.getValue("data-points.json")) as J.Arr
        assertTrue(omh.l.isEmpty())
    }

    // ------------------------------------------------------------ the README and the last export's line

    @Test fun readmeNamesEveryCodeAndSchema() {
        val fhir = OpenExport.readme(OpenFmt.FHIR, emptyList(), meta)
        for (c in listOf("8867-4", "93832-4", "41950-7", "40443-4", "9279-1", "2708-6", "59408-5", "29463-7")) assertTrue(c, fhir.contains(c))
        assertTrue(fhir.contains("80404-7")) // says why HRV does not take it
        val omh = OpenExport.readme(OpenFmt.OMH, emptyList(), meta)
        for (n in listOf("heart-rate 1.0", "sleep-duration 1.0", "step-count 1.0", "body-weight 1.0", "calories-burned 1.0")) assertTrue(n, omh.contains(n))
        assertTrue(omh.contains("only in the CSV"))
        for (t in listOf(fhir, omh, OpenExport.readme(OpenFmt.CSV, emptyList(), meta))) assertFalse(t.contains('!'))
    }

    @Test fun lastExportLineRoundTrips() {
        val l = OpenLast(1_000L, OpenFmt.OMH, OpenSpan.YEAR, "airlive-omh-365-days-2026-03-18-0915.zip", "Downloads > Air Live", 12_345L, 300, 280, 290_000L)
        assertEquals(l, OpenLast.parse(l.line()))
        assertNull(OpenLast.parse("garbled"))
        assertEquals(OpenFmt.FHIR, OpenFmt.of(null)); assertEquals(OpenSpan.MONTH, OpenSpan.of("nonsense"))
    }

    @Test fun privacyParagraphSaysWhatIsKeptAndThatNothingIsSent() {
        assertTrue(FormatsText.PRIVACY.contains("private storage"))
        assertTrue(FormatsText.PRIVACY.contains("sends neither file anywhere"))
        assertFalse(FormatsText.PRIVACY.contains('!'))
        for (t in FormatsText.FEATURES.keys + FormatsText.FEATURES.values) assertFalse(t.contains('!'))
    }
}
