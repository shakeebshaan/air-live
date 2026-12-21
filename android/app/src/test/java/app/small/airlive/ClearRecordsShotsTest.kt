package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.11 fork R renders: O11 the blood pressure card (Heart tab) and screen (readings, the 7-day routine, type a reading),
 * O16 the blood tests card (Trends) and screen (each marker against its report's own range, type a result), O12 the doctor
 * sheet (Trends card, Band and data, the screen's preview, and the PDF page itself drawn on a canvas). Made-up values only.
 */
internal object RecordsSamples {
    val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Sample34.today
    val nowMs: Long = Sample.now.toEpochMilli()

    private fun at(d: LocalDate, h: Int, m: Int) = d.atStartOfDay(zone).plusMinutes(h * 60L + m).toInstant().toEpochMilli()

    /** A finished routine 20 days ago, a running one from 2 days ago (day 3 today), and readings on other days. */
    val pastStart: LocalDate = today.minusDays(20)
    val runStart: LocalDate = today.minusDays(2)

    private fun pair(d: LocalDate, h: Int, m: Int, k: Int, src: String?): List<BpReading> = listOf(
        BpReading(at(d, h, m), 118 + (k * 7) % 13, 76 + (k * 5) % 9, if (src == null) 62 + k % 7 else null, if (src == null) "left" else null, src),
        BpReading(at(d, h, m + 1), 116 + (k * 7) % 13, 75 + (k * 5) % 9, if (src == null) 61 + k % 7 else null, if (src == null) "left" else null, src),
    )

    val app: List<BpReading> by lazy {
        // the cuff app's readings: the finished routine (all 7 days, morning and evening) and a few loose ones
        (0 until 7).flatMap { d -> pair(pastStart.plusDays(d.toLong()), 7, 10, d, "Cuff app") + pair(pastStart.plusDays(d.toLong()), 21, 15, d + 3, "Cuff app") } +
            listOf(35, 31, 9, 6).map { b -> BpReading(at(today.minusDays(b.toLong()), 8, 40), 121 + b % 5, 79 + b % 3, src = "Cuff app") }
    }

    val typed: List<BpReading> by lazy {
        // typed: the running routine (day 1 both slots, day 2 morning both and evening one, today's morning both)
        pair(runStart, 7, 5, 1, null) + pair(runStart, 21, 0, 2, null) + pair(runStart.plusDays(1), 7, 20, 3, null) +
            pair(runStart.plusDays(1), 21, 30, 4, null).take(1) + pair(today, 7, 0, 5, null)
    }

    val labs: List<LabEntry> = listOf(
        LabEntry(1, today.minusDays(200), "hb", "Haemoglobin", 13.6, "g/dL", 12.0, 16.0),
        LabEntry(2, today.minusDays(200), "glucose", "Fasting glucose", 96.0, "mg/dL", 70.0, 99.0),
        LabEntry(3, today.minusDays(200), "ldl", "LDL cholesterol", 128.0, "mg/dL", null, 130.0),
        LabEntry(4, today.minusDays(200), "vitd", "Vitamin D", 18.0, "ng/mL", 30.0, 100.0),
        LabEntry(5, today.minusDays(20), "hb", "Haemoglobin", 13.9, "g/dL", 13.0, 17.0),
        LabEntry(6, today.minusDays(20), "glucose", "Fasting glucose", 104.0, "mg/dL", 70.0, 99.0),
        LabEntry(7, today.minusDays(20), "ldl", "LDL cholesterol", 112.0, "mg/dL", null, 130.0),
        LabEntry(8, today.minusDays(20), "hdl", "HDL cholesterol", 52.0, "mg/dL", 40.0, null),
        LabEntry(9, today.minusDays(20), "vitd", "Vitamin D", 26.0, "ng/mL", 30.0, 100.0),
        LabEntry(10, today.minusDays(20), "tsh", "TSH", 2.1, "mIU/L", 0.4, 4.0),
        LabEntry(11, today.minusDays(20), Recs.OTHER, "Made-up marker", 3.2, "units", null, null),
    )

    val from30: LocalDate = today.minusDays(29)

    val extra: SheetExtra = SheetExtra(
        from30, today,
        (0..29).associate { k -> today.minusDays(k.toLong()) to (18 + (k * 11) % 37) },
        listOf(
            SheetNote(at(today.minusDays(1), 13, 5), "Meal"),
            SheetNote(at(today.minusDays(4), 8, 10), "Coffee"),
            SheetNote(at(today.minusDays(9), 18, 0), "Long walk with a friend"),
            SheetNote(at(today.minusDays(15), 22, 30), "Medicine"),
        ),
        nowMs,
    )

    val full: RecordsUi = RecordsUi(
        ready = true, typedBp = typed, hcBp = app, routines = listOf(pastStart, runStart), labs = labs, extra = extra,
        made = listOf(SheetFile(Recs.sheetName(today.minusDays(32), today.minusDays(3), nowMs - 3 * Recs.DAY), nowMs - 3 * Recs.DAY, today.minusDays(32), today.minusDays(3))),
    )
    /** No routine running (the finished one only), nothing made yet. */
    val noRun: RecordsUi = full.copy(routines = listOf(pastStart), made = emptyList())
    /** Two typed readings only: no usual range yet. */
    val few: RecordsUi = RecordsUi(ready = true, typedBp = typed.takeLast(2), hcBp = emptyList(), routines = emptyList())
    /** Nothing at all, Health Connect's blood pressure read not allowed. */
    val empty: RecordsUi = RecordsUi(ready = true, hcBp = emptyList(), hcAllowed = false)
    /** The sheet screen before the phone side worked the range out. */
    val working: RecordsUi = full.copy(extra = null)

    fun ui(r: RecordsUi = full, st: UiState = CS.ui): UiState = st.copy(out = st.out.copy(records = r))

    val sheet: Sheet by lazy {
        val s = ui()
        Recs.sheet(from30, today, s.insight?.year.orEmpty(), s.out.scale.weighIns.map { it.t to it.kg }, extra.active, full.bp, labs, extra.notes, zone)
    }
}

class ClearRecordsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // O11
    @Test fun bpCard() = paparazzi.afterAlone(RecordsSamples.ui(), "Heart") { BloodPressureCard(it) }
    @Test fun bpCardNoUsualYet() = paparazzi.afterAlone(RecordsSamples.ui(RecordsSamples.few), "Heart", only = false) { BloodPressureCard(it) }
    @Test fun bpScreenRoutineRunning() = paparazzi.both(RecordsSamples.ui(), tab = 1, stack = listOf(X411.ROUTE + "records/bp"))
    @Test fun bpScreenNoRoutine() = paparazzi.both(RecordsSamples.ui(RecordsSamples.noRun), tab = 1, stack = listOf(X411.ROUTE + "records/bp"))
    @Test fun bpScreenEmpty() = paparazzi.both(RecordsSamples.ui(RecordsSamples.empty), tab = 1, stack = listOf(X411.ROUTE + "records/bp"))
    @Test fun bpTypeReading() = paparazzi.both(RecordsSamples.ui(), tab = 1, stack = listOf(X411.ROUTE + "records/bp", X411.ROUTE + "records/bp/add"))

    // O16
    @Test fun labsCard() = paparazzi.afterAlone(RecordsSamples.ui(), "Trends") { BloodTestsTrendsCard(it) }
    @Test fun labsCardEmpty() = paparazzi.afterAlone(RecordsSamples.ui(RecordsSamples.empty), "Trends", only = false) { BloodTestsTrendsCard(it) }
    @Test fun labsScreen() = paparazzi.both(RecordsSamples.ui(), tab = 4, stack = listOf(X411.ROUTE + "records/labs"))
    @Test fun labsTypeResult() = paparazzi.both(RecordsSamples.ui(), tab = 4, stack = listOf(X411.ROUTE + "records/labs", X411.ROUTE + "records/labs/add"))

    // O12
    @Test fun sheetCard() = paparazzi.afterAlone(RecordsSamples.ui(), "Trends") { DoctorSheetTrendsCard(it) }
    @Test fun sheetCardNoneMade() = paparazzi.afterAlone(RecordsSamples.ui(RecordsSamples.noRun), "Trends", only = false) { DoctorSheetTrendsCard(it) }
    @Test fun bandAndDataSection() = paparazzi.afterAlone(RecordsSamples.ui(), "Band and data") { DoctorSheetSection(it) }
    @Test fun sheetScreen() = paparazzi.both(RecordsSamples.ui(), tab = 4, stack = listOf(X411.ROUTE + "records/sheet"))
    @Test fun sheetScreenWorkingOut() = paparazzi.both(RecordsSamples.ui(RecordsSamples.working), tab = 4, stack = listOf(X411.ROUTE + "records/sheet"))

    /** The PDF page itself (595 x 842 points), drawn by the same code on a canvas: white paper in both themes. */
    @Test fun pdfPage() = paparazzi.snapshot("page") {
        Box(Modifier.fillMaxSize().background(Color(0xFFE6E8EE)).padding(16.dp)) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(595f / 842f).background(Color.White)) {
                drawIntoCanvas { c ->
                    val k = size.width / 595f
                    c.nativeCanvas.save()
                    c.nativeCanvas.scale(k, k)
                    RecordsWork.drawPage(c.nativeCanvas, RecordsSamples.sheet, RecordsSamples.zone, RecordsSamples.nowMs)
                    c.nativeCanvas.restore()
                }
            }
        }
    }
}
