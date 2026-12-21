package app.small.airlive

import android.content.Context
import android.content.Intent
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.11 fork R: what you log for a doctor. O11 blood pressure log (readings from any cuff app that saves to Health
 * Connect, or typed; the 7-day home routine: morning and evening, two readings each, the averages of days 2 to 7), O16
 * blood-test log (results typed from a lab report, each with the range printed on that report; only what lies outside that
 * range is marked), O12 the doctor sheet (one PDF page for any date range, made on the phone; only you send it). Kept in
 * filesDir/records (private, no backup, never uploaded). This file is the pure part; RecordsAndroid.kt reads Health
 * Connect, the band's minutes and the notes, draws the PDF and posts the routine's reminders.
 * The numbers and your usual range only: no category words, no verdict, no advice.
 */

// ---------------------------------------------------------------- O11 blood pressure

/** One reading: systolic / diastolic mmHg, the pulse if typed, the arm if said. [src] null = typed here, else the app that saved it. */
data class BpReading(val t: Long, val sys: Int, val dia: Int, val pulse: Int? = null, val arm: String? = null, val src: String? = null) {
    val typed: Boolean get() = src == null
    fun line(): String = "$t,$sys,$dia,${pulse ?: ""},${arm.orEmpty()}"

    companion object {
        fun parse(l: String): BpReading? {
            val p = l.trim().split(',')
            if (p.size < 3) return null
            val t = p[0].toLongOrNull() ?: return null
            val sys = p[1].toIntOrNull() ?: return null
            val dia = p[2].toIntOrNull() ?: return null
            return BpReading(t, sys, dia, p.getOrNull(3)?.toIntOrNull(), p.getOrNull(4)?.takeIf { it in Recs.ARMS })
        }
    }
}

/** Your usual range: the middle half (25th to 75th percentile) of each number over the last [Recs.USUAL_DAYS] days. */
data class BpUsual(val sysLo: Int, val sysHi: Int, val diaLo: Int, val diaHi: Int, val n: Int)

enum class BpSlot(val word: String, val fromH: Int, val toH: Int) {
    MORNING("Morning", 4, 12), EVENING("Evening", 16, 24);

    fun has(hour: Int): Boolean = hour in fromH until toH
}

/** One slot of the routine: day 0..6, morning or evening, readings taken in its window. */
data class BpFill(val day: Int, val slot: BpSlot, val n: Int)

/** The routine's averages over days 2 to 7, beside the band's resting heart rate and the nights' asleep of the same days. */
data class BpRoutineResult(
    val sys: Double, val dia: Double, val n: Int, val pulse: Double?,
    val rest: Double?, val restN: Int, val asleep: Double?, val asleepN: Int,
)

/** A routine as it stands: started [start]; [today] = today's day index (0..6), 7 = finished. */
data class BpRoutine(
    val start: LocalDate, val today: Int, val fills: List<BpFill>, val counted: Int, val result: BpRoutineResult?,
) {
    val finished: Boolean get() = today >= Recs.ROUTINE_DAYS
    val done: Int get() = fills.sumOf { minOf(it.n, Recs.PER_SLOT) }
    val end: LocalDate get() = start.plusDays(Recs.ROUTINE_DAYS - 1L)
}

// ---------------------------------------------------------------- O16 blood tests

data class Marker(val id: String, val name: String, val unit: String)

enum class LabMark(val words: String?) {
    ABOVE("above the report's range"), BELOW("below the report's range"), INSIDE(null), NO_RANGE(null)
}

/** One result typed from a lab report: [marker] = a [Recs.MARKERS] id or "other" with your own [name]. */
data class LabEntry(
    val added: Long, val date: LocalDate, val marker: String, val name: String, val value: Double, val unit: String,
    val low: Double?, val high: Double?,
) {
    val mark: LabMark get() = Recs.mark(value, low, high)
    /** The key a chart groups by: the marker id, or the name for "other". */
    val key: String get() = if (marker == Recs.OTHER) "other:" + name.trim().lowercase(Locale.US) else marker

    fun line(): String = listOf(
        added.toString(), date.toString(), marker, Recs.clean(name), Recs.num(value), Recs.clean(unit),
        low?.let { Recs.num(it) } ?: "", high?.let { Recs.num(it) } ?: "",
    ).joinToString(",")

    companion object {
        fun parse(l: String): LabEntry? {
            val p = l.trim().split(',')
            if (p.size < 8) return null
            return try {
                LabEntry(
                    p[0].toLong(), LocalDate.parse(p[1]), p[2], p[3], p[4].toDouble().takeIf { it.isFinite() } ?: return null, p[5],
                    p[6].toDoubleOrNull()?.takeIf { it.isFinite() }, p[7].toDoubleOrNull()?.takeIf { it.isFinite() },
                )
            } catch (_: Exception) { null }
        }
    }
}

/** The Trends card's facts: the newest report's date, markers kept, how many newest values lie outside their report's range. */
data class LabSum(val newest: LocalDate, val markers: Int, val outside: Int, val entries: Int)

// ---------------------------------------------------------------- O12 the doctor sheet

enum class Trend(val word: String) { RISING("rising"), FALLING("falling"), STEADY("steady") }

/** The doctor sheet's number rows: label, unit, decimals, the steady band (half each side) and what one value stands for. */
enum class SheetKind(val label: String, val unit: String, val dec: Int, val band: Double, val per: String, val src: String) {
    REST("Resting heart rate", "bpm", 0, 2.0, "days", "Band synced"),
    HRV("HRV (RMSSD)", "ms", 0, 3.0, "nights", "Band synced"),
    BREATH("Breathing rate asleep", "a minute", 1, 0.5, "nights", "Band synced"),
    SPO2("SpO2 asleep", "%", 1, 0.5, "nights", "Band synced"),
    SLEEP("Sleep length", "", 0, 15.0, "nights", "Band synced"),
    WEIGHT("Weight", "kg", 1, 0.5, "days", "Scale app or typed"),
    ACTIVE("Active minutes", "min a day", 0, 5.0, "days", "Worked out from the band's minutes");

    fun fmt(v: Double): String = if (this == SLEEP) Fmt.dur(v.roundToInt()) else Fmt.num(v, dec) + if (unit.isEmpty()) "" else (if (unit == "%") " %" else " $unit")
}

/** One number row: the range's average, lowest and highest day, the days behind it and its direction. */
data class SheetRow(val kind: SheetKind, val avg: Double?, val low: Double?, val high: Double?, val n: Int, val dir: Trend?, val why: String? = null)

/** Bed-time regularity: the spread (standard deviation) of bed times over the range's nights. */
data class SheetRegular(val bedSd: Int, val nights: Int)

data class SheetBp(val sys: Double, val dia: Double, val sysLo: Int, val sysHi: Int, val diaLo: Int, val diaHi: Int, val n: Int)

data class SheetNote(val t: Long, val words: String)

data class Sheet(
    val from: LocalDate, val to: LocalDate, val rows: List<SheetRow>, val regular: SheetRegular?, val bp: SheetBp?,
    val labs: List<LabEntry>, val notes: List<SheetNote>, val notesMore: Int,
)

/** What the phone side worked out for a range: active minutes a day (null = no zones), the notes in it, when. */
data class SheetExtra(val from: LocalDate, val to: LocalDate, val active: Map<LocalDate, Int>?, val notes: List<SheetNote>, val at: Long)

data class SheetFile(val name: String, val at: Long, val from: LocalDate, val to: LocalDate)

// ---------------------------------------------------------------- state and commands

data class RecordsUi(
    val ready: Boolean = false,
    /** O11: readings typed here, oldest first. */
    val typedBp: List<BpReading> = emptyList(),
    /** O11: readings any app saved to Health Connect (null = not read yet). */
    val hcBp: List<BpReading>? = null,
    /** False = Health Connect's blood pressure read is not allowed (typed readings only then). */
    val hcAllowed: Boolean = true,
    /** O11: the start dates of the 7-day routines, oldest first (the last may still run). */
    val routines: List<LocalDate> = emptyList(),
    /** O16: every result typed, oldest first. */
    val labs: List<LabEntry> = emptyList(),
    /** O12: the range the sheet screen shows, worked out on the phone side. */
    val extra: SheetExtra? = null,
    /** O12: the sheets made, newest first (at most [Recs.KEEP_SHEETS]). */
    val made: List<SheetFile> = emptyList(),
    val making: Boolean = false,
    val note: String? = null,
) {
    /** Typed and Health Connect readings, oldest first; a typed one with the same numbers within 5 minutes of an app's is left out. */
    val bp: List<BpReading> get() = Recs.merge(typedBp, hcBp.orEmpty())
}

sealed interface RecordsCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/records: drop this part's live state. */
    data object Cleared : RecordsCmd
    data class AddBp(val r: BpReading) : RecordsCmd
    data class DeleteBp(val t: Long) : RecordsCmd
    /** Read Health Connect's blood pressure again. */
    data object Refresh : RecordsCmd
    data object StartRoutine : RecordsCmd
    data object StopRoutine : RecordsCmd
    data class AddLab(val e: LabEntry) : RecordsCmd
    data class DeleteLab(val added: Long) : RecordsCmd
    /** The sheet screen shows [from]..[to]: work out what only the phone side can (active minutes, notes). */
    data class Prepare(val from: LocalDate, val to: LocalDate) : RecordsCmd
    /** Make the PDF page for [from]..[to] and open the share sheet. */
    data class Make(val from: LocalDate, val to: LocalDate) : RecordsCmd
    /** Open the share sheet again for a sheet already made. */
    data class Resend(val name: String) : RecordsCmd
}

// ---------------------------------------------------------------- the arithmetic

object Recs {
    const val DAY = 86_400_000L
    const val USUAL_DAYS = 30
    const val USUAL_MIN = 5
    const val ROUTINE_DAYS = 7
    const val PER_SLOT = 2
    /** The routine's averages show from this many readings in days 2 to 7. */
    const val RESULT_MIN = 12
    const val KEEP_SHEETS = 5
    const val NOTES_MAX = 10
    const val REMIND_KEY = "o11.remind"
    val REMIND_AT: List<Int> = listOf(7 * 60, 21 * 60)
    val ARMS = setOf("left", "right")
    const val OTHER = "other"
    /** A typed reading within this of an app's with the same numbers is the same reading. */
    const val SAME_MS = 5 * 60_000L

    /** About 20 common markers, each with the unit most reports print (the unit stays editable). */
    val MARKERS: List<Marker> = listOf(
        Marker("hb", "Haemoglobin", "g/dL"),
        Marker("glucose", "Fasting glucose", "mg/dL"),
        Marker("hba1c", "HbA1c", "%"),
        Marker("chol", "Total cholesterol", "mg/dL"),
        Marker("ldl", "LDL cholesterol", "mg/dL"),
        Marker("hdl", "HDL cholesterol", "mg/dL"),
        Marker("tg", "Triglycerides", "mg/dL"),
        Marker("creat", "Creatinine", "mg/dL"),
        Marker("egfr", "eGFR", "mL/min/1.73m²"),
        Marker("urea", "Urea", "mg/dL"),
        Marker("alt", "ALT", "U/L"),
        Marker("ast", "AST", "U/L"),
        Marker("tsh", "TSH", "mIU/L"),
        Marker("vitd", "Vitamin D", "ng/mL"),
        Marker("b12", "Vitamin B12", "pg/mL"),
        Marker("ferritin", "Ferritin", "ng/mL"),
        Marker("iron", "Iron", "µg/dL"),
        Marker("crp", "CRP", "mg/L"),
        Marker("uric", "Uric acid", "mg/dL"),
        Marker("na", "Sodium", "mmol/L"),
        Marker("k", "Potassium", "mmol/L"),
        Marker("ca", "Calcium", "mg/dL"),
    )

    fun marker(id: String): Marker? = MARKERS.firstOrNull { it.id == id }

    // ---- files (written whole: tmp + rename)

    fun clean(s: String): String = s.replace(',', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(40)

    fun num(v: Double): String = if (v == Math.floor(v) && abs(v) < 1e9) v.toLong().toString() else String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')

    fun atomic(f: File, text: String) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    fun readBp(dir: File): List<BpReading> = read(File(dir, "bp.csv"), BpReading::parse).sortedBy { it.t }
    fun writeBp(dir: File, l: List<BpReading>) = atomic(File(dir, "bp.csv"), l.sortedBy { it.t }.joinToString("") { it.line() + "\n" })
    fun readLabs(dir: File): List<LabEntry> = read(File(dir, "labs.csv"), LabEntry::parse).sortedWith(compareBy({ it.date }, { it.added }))
    fun writeLabs(dir: File, l: List<LabEntry>) = atomic(File(dir, "labs.csv"), l.joinToString("") { it.line() + "\n" })
    fun readRoutines(dir: File): List<LocalDate> = read(File(dir, "routines.csv")) { s -> try { LocalDate.parse(s.trim()) } catch (_: Exception) { null } }.distinct().sorted()
    fun writeRoutines(dir: File, l: List<LocalDate>) = atomic(File(dir, "routines.csv"), l.sorted().joinToString("") { "$it\n" })

    private fun <T> read(f: File, parse: (String) -> T?): List<T> =
        try { if (f.exists()) f.zLines().filter { it.isNotBlank() }.mapNotNull(parse) else emptyList() } catch (_: Exception) { emptyList() }

    // ---- O11

    /** Why a typed reading cannot be kept (null = fine): the numbers a home cuff can show, systolic above diastolic. */
    fun bpProblem(sys: Int?, dia: Int?, pulse: Int?): String? = when {
        sys == null || dia == null -> "Type both numbers."
        sys !in 60..260 -> "The upper number is between 60 and 260 on a home cuff."
        dia !in 30..160 -> "The lower number is between 30 and 160 on a home cuff."
        sys <= dia -> "The upper number is the larger one."
        pulse != null && pulse !in 30..220 -> "The pulse is between 30 and 220."
        else -> null
    }

    /** Typed and app readings, oldest first; a typed one with the same numbers within [SAME_MS] of an app's one is left out. */
    fun merge(typed: List<BpReading>, hc: List<BpReading>): List<BpReading> =
        (typed.filter { t -> hc.none { h -> h.sys == t.sys && h.dia == t.dia && abs(h.t - t.t) <= SAME_MS } } + hc).sortedBy { it.t }

    /** The 25th to 75th percentile of each number over the [USUAL_DAYS] days to [now]; null from fewer than [USUAL_MIN] readings. */
    fun usual(all: List<BpReading>, now: Long): BpUsual? {
        val rs = all.filter { it.t in (now - USUAL_DAYS * DAY + 1)..now }
        if (rs.size < USUAL_MIN) return null
        val s = rs.map { it.sys.toDouble() }.sorted()
        val d = rs.map { it.dia.toDouble() }.sorted()
        return BpUsual(
            Stats.pctl(s, 0.25).roundToInt(), Stats.pctl(s, 0.75).roundToInt(),
            Stats.pctl(d, 0.25).roundToInt(), Stats.pctl(d, 0.75).roundToInt(), rs.size,
        )
    }

    /** The newest reading at or before [upTo]. */
    fun latest(all: List<BpReading>, upTo: Long): BpReading? = all.lastOrNull { it.t <= upTo }

    /** The routine running on [today] (started within the last 7 days), or null. */
    fun running(starts: List<LocalDate>, today: LocalDate): LocalDate? =
        starts.lastOrNull()?.takeIf { !it.isAfter(today) && today.isBefore(it.plusDays(ROUTINE_DAYS.toLong())) }

    /**
     * The routine from [start]: each day's morning (04:00-12:00) and evening (16:00-24:00) slot with its readings, and from
     * [RESULT_MIN] readings in days 2 to 7 (day 1 is left out, as the home routine does) their averages, beside the band's
     * resting heart rate and the nights' asleep (the night that ended on each of those days) of the same days.
     */
    fun routine(start: LocalDate, all: List<BpReading>, today: LocalDate, zone: ZoneId, days: Map<LocalDate, DayRec>): BpRoutine {
        val idx = (today.toEpochDay() - start.toEpochDay()).toInt().coerceIn(0, ROUTINE_DAYS)
        val inWin = HashMap<Pair<Int, BpSlot>, MutableList<BpReading>>()
        for (r in all) {
            val z = Instant.ofEpochMilli(r.t).atZone(zone)
            val d = (z.toLocalDate().toEpochDay() - start.toEpochDay()).toInt()
            if (d !in 0 until ROUTINE_DAYS) continue
            val slot = BpSlot.entries.firstOrNull { it.has(z.hour) } ?: continue
            inWin.getOrPut(d to slot) { ArrayList() } += r
        }
        val fills = (0 until ROUTINE_DAYS).flatMap { d -> BpSlot.entries.map { BpFill(d, it, inWin[d to it]?.size ?: 0) } }
        val counted = inWin.filterKeys { it.first >= 1 }.values.flatten()
        val result = if (counted.size < RESULT_MIN) null else {
            val dates = (1 until ROUTINE_DAYS).map { start.plusDays(it.toLong()) }
            val rests = dates.mapNotNull { days[it]?.rest }
            val asleep = dates.mapNotNull { days[it]?.night?.asleep?.toDouble() }
            BpRoutineResult(
                counted.map { it.sys.toDouble() }.average(), counted.map { it.dia.toDouble() }.average(), counted.size,
                counted.mapNotNull { it.pulse?.toDouble() }.takeIf { it.isNotEmpty() }?.average(),
                rests.takeIf { it.isNotEmpty() }?.average(), rests.size, asleep.takeIf { it.isNotEmpty() }?.average(), asleep.size,
            )
        }
        return BpRoutine(start, idx, fills, counted.size, result)
    }

    /** The next reminder time after [now] while the routine from [start] runs (07:00 and 21:00 local), or null. */
    fun nextRemind(start: LocalDate?, now: Long, zone: ZoneId): Long? {
        start ?: return null
        for (d in 0 until ROUTINE_DAYS) {
            val day = start.plusDays(d.toLong())
            for (m in REMIND_AT) {
                val t = WallClock.at(day, m, zone) // C-50 f: 07:00 and 21:00 on the wall clock on a clock-change day too
                if (t > now) return t
            }
        }
        return null
    }

    // ---- O16

    /** Outside the report's own range only: above its high, below its low; no range printed = nothing to mark. */
    fun mark(v: Double, low: Double?, high: Double?): LabMark = when {
        low == null && high == null -> LabMark.NO_RANGE
        high != null && v > high -> LabMark.ABOVE
        low != null && v < low -> LabMark.BELOW
        else -> LabMark.INSIDE
    }

    /** Why a typed result cannot be kept (null = fine). */
    fun labProblem(name: String, value: Double?, low: Double?, high: Double?): String? = when {
        name.isBlank() -> "Name the marker."
        value == null || !value.isFinite() || value < 0 -> "Type the value as printed."
        low != null && high != null && low > high -> "The range's low end is the smaller number."
        else -> null
    }

    /** A decimal typed with a point or a comma; blank = null. */
    fun dec(s: String): Double? = s.trim().replace(',', '.').takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** Each marker's results, oldest first, keyed by [LabEntry.key], in the order of [MARKERS] then your own. */
    fun byMarker(all: List<LabEntry>): List<Pair<String, List<LabEntry>>> {
        val g = all.groupBy { it.key }
        val order = MARKERS.map { it.id }
        return g.entries.sortedWith(compareBy({ order.indexOf(it.key).let { i -> if (i < 0) order.size else i } }, { it.value.first().name.lowercase(Locale.US) }))
            .map { it.key to it.value.sortedWith(compareBy({ e -> e.date }, { e -> e.added })) }
    }

    fun labSum(all: List<LabEntry>): LabSum? {
        if (all.isEmpty()) return null
        val newest = byMarker(all).map { it.second.last() }
        return LabSum(all.maxOf { it.date }, newest.size, newest.count { it.mark == LabMark.ABOVE || it.mark == LabMark.BELOW }, all.size)
    }

    // ---- O12

    /** First half of the range against the second (split at its middle day), 2 values each at least: steady while the averages differ by [SheetKind.band] or less. */
    fun trend(kind: SheetKind, vals: List<Pair<LocalDate, Double>>, from: LocalDate, to: LocalDate): Trend? {
        val mid = from.plusDays((to.toEpochDay() - from.toEpochDay() + 1) / 2)
        val a = vals.filter { it.first.isBefore(mid) }.map { it.second }
        val b = vals.filter { !it.first.isBefore(mid) }.map { it.second }
        if (a.size < 2 || b.size < 2) return null
        val d = b.average() - a.average()
        return when {
            abs(d) <= kind.band -> Trend.STEADY
            d > 0 -> Trend.RISING
            else -> Trend.FALLING
        }
    }

    fun row(kind: SheetKind, vals: List<Pair<LocalDate, Double>>, from: LocalDate, to: LocalDate, why: String? = null): SheetRow {
        val v = vals.filter { !it.first.isBefore(from) && !it.first.isAfter(to) && it.second.isFinite() }.sortedBy { it.first }
        if (v.isEmpty()) return SheetRow(kind, null, null, null, 0, null, why)
        val xs = v.map { it.second }
        return SheetRow(kind, xs.average(), xs.min(), xs.max(), v.size, trend(kind, v, from, to))
    }

    /** Minutes after noon of a bed time (so 23:30 and 00:30 are an hour apart). */
    fun bedMin(start: Instant, zone: ZoneId): Int {
        val z = start.atZone(zone)
        return (z.hour * 60 + z.minute - 12 * 60 + 24 * 60) % (24 * 60)
    }

    /** The spread (population standard deviation, minutes) of bed times over the range's nights; from 5 nights. */
    fun regular(nights: List<Sleep>, zone: ZoneId): SheetRegular? {
        if (nights.size < 5) return null
        val b = nights.map { bedMin(it.start, zone).toDouble() }
        val m = b.average()
        return SheetRegular(sqrt(b.sumOf { (it - m) * (it - m) } / b.size).roundToInt(), nights.size)
    }

    fun bpSum(all: List<BpReading>, from: LocalDate, to: LocalDate, zone: ZoneId): SheetBp? {
        val rs = all.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate().let { d -> !d.isBefore(from) && !d.isAfter(to) } }
        if (rs.isEmpty()) return null
        return SheetBp(rs.map { it.sys.toDouble() }.average(), rs.map { it.dia.toDouble() }.average(), rs.minOf { it.sys }, rs.maxOf { it.sys }, rs.minOf { it.dia }, rs.maxOf { it.dia }, rs.size)
    }

    /**
     * The page for [from]..[to]: the band's numbers a day from the kept day lines ([days]: resting heart rate, HRV, breathing
     * rate and SpO2 asleep, the night's asleep), weight a day (the day's last weigh-in from [weighs], else the day line's),
     * active minutes a day ([active]: Views.activeMinutes on whole days, C-31), bed-time regularity, blood pressure,
     * the blood tests in the range and the newest [NOTES_MAX] notes. Averages, lowest and highest, nothing scored.
     */
    fun sheet(
        from: LocalDate, to: LocalDate, days: List<DayRec>, weighs: List<Pair<Long, Double>>, active: Map<LocalDate, Int>?,
        bp: List<BpReading>, labs: List<LabEntry>, notes: List<SheetNote>, zone: ZoneId,
    ): Sheet {
        val ds = days.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }
        fun of(f: (DayRec) -> Double?) = ds.mapNotNull { d -> f(d)?.let { d.date to it } }
        val w = weighs.groupBy { Instant.ofEpochMilli(it.first).atZone(zone).toLocalDate() }.mapValues { e -> e.value.maxBy { it.first }.second }
        val weight = if (w.isNotEmpty()) w.entries.map { it.key to it.value } else of { it.weight }
        val rows = listOf(
            row(SheetKind.REST, of { it.rest }, from, to),
            row(SheetKind.HRV, of { it.hrv }, from, to),
            row(SheetKind.BREATH, of { it.breath }, from, to),
            row(SheetKind.SPO2, of { it.spo2 }, from, to),
            row(SheetKind.SLEEP, of { it.night?.asleep?.toDouble() }, from, to),
            row(SheetKind.WEIGHT, weight, from, to),
            row(SheetKind.ACTIVE, active?.entries?.map { it.key to it.value.toDouble() }.orEmpty(), from, to,
                if (active == null) "needs your age for your heart zones" else null),
        )
        val inNotes = notes.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate().let { d -> !d.isBefore(from) && !d.isAfter(to) } }.sortedByDescending { it.t }
        return Sheet(
            from, to, rows, regular(ds.mapNotNull { it.night }, zone), bpSum(bp, from, to, zone),
            labs.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }.sortedWith(compareBy({ it.date }, { it.name })),
            inNotes.take(NOTES_MAX), (inNotes.size - NOTES_MAX).coerceAtLeast(0),
        )
    }

    /**
     * Active minutes a day, by the rule of Activity's Active minutes ([Views.activeMinutes], F33): a band minute at 40-59 %
     * of the heart rate reserve counts once, 60 % or more twice. Critic C-31 (round 2): only whole days before [today]
     * (today is still adding up) and only days the band was worn [Views.ACTIVE_WORN] minutes or more (a day mostly off the
     * wrist is unknown, not a low day), so the sheet and the Activity tab give the same number for the same day.
     */
    fun activeMinutes(mins: Map<LocalDate, Minutes>, z: Zones, today: LocalDate): Map<LocalDate, Int> =
        mins.filterKeys { it.isBefore(today) }.mapNotNull { (d, m) -> Views.activeMinutes(m.hr, z)?.let { d to it } }.toMap()

    /** "1 Dec – 30 Dec 2026" (the sheet's title line). */
    fun rangeWords(from: LocalDate, to: LocalDate): String = "${Fmt.dayMonth(from)}${if (from.year != to.year) " ${from.year}" else ""} – ${Fmt.dayMonth(to)} ${to.year}"

    fun sheetName(from: LocalDate, to: LocalDate, at: Long): String = "air-live-doctor-sheet-$from-to-$to-$at.pdf"

    fun parseSheetName(n: String): SheetFile? {
        val m = Regex("^air-live-doctor-sheet-(\\d{4}-\\d{2}-\\d{2})-to-(\\d{4}-\\d{2}-\\d{2})-(\\d+)\\.pdf$").find(n) ?: return null
        return try { SheetFile(n, m.groupValues[3].toLong(), LocalDate.parse(m.groupValues[1]), LocalDate.parse(m.groupValues[2])) } catch (_: Exception) { null }
    }
}

// ---------------------------------------------------------------- the trust layer and privacy

object RecordsText {
    const val PRIVACY = "Blood pressure, blood tests and the doctor sheet (4.11): the blood pressure readings you type, the start " +
        "dates of your 7-day routines and the blood-test results you type from a lab report stay on this phone in the app's " +
        "private storage (filesDir/records) until you delete them, and go with Delete all history. Readings a cuff app saved to " +
        "Health Connect are read there, on this phone, and not copied. A doctor sheet is made on this phone as a PDF (the newest " +
        "5 kept in the same folder) and leaves the phone only when you share it yourself, to whom you pick in Android's share sheet."
    val CARDS: Map<String, Src> = mapOf(
        "Blood pressure" to Src.PHONE,
        "Blood tests" to Src.PHONE,
        "Doctor sheet" to Src.WORKED,
    )
    val NO_SUM: Map<String, String> = mapOf(
        "Blood pressure" to "the cuff's own reading, typed or saved by its app; the usual range under it is the middle half of 30 days' readings, named",
        "Blood tests" to "counts of the results you typed and of the newest ones outside their report's own range",
        "Doctor sheet" to "a tool: its numbers have their own sums on the sheet",
    )
    val FEATURES: Map<String, String> = mapOf(
        "Blood pressure readings from your cuff" to "a log of your own cuff readings, typed or from a cuff app",
        "Type a blood pressure reading" to "a form for one reading from your cuff",
        "The home routine for blood pressure" to "a guided week of morning and evening readings",
        "Results typed from your lab reports" to "a log of lab results with each report's own range",
        "Type a result from a lab report" to "a form for one result and its report's range",
        "One page for a doctor" to "a page made on this phone from your own numbers",
    )
    val NUMS: List<Num> = listOf(
        Num("bpUsual", Src.WORKED, listOf("Your usual blood pressure range"),
            "Not a judgement of your blood pressure: the middle half of your own readings, nothing more.",
            "It is only as good as the readings behind it: a cuff on the wrong arm size or a reading straight after effort moves it.",
            keys = listOf("Usual range")),
        Num("bpRoutine", Src.WORKED, listOf("The averages of the home routine"),
            "Not a diagnosis: the averages of the readings you took in the routine's days 2 to 7.",
            "Missed slots and readings taken outside the morning and evening windows are not counted.",
            keys = listOf("Routine averages")),
    )
}

// ---------------------------------------------------------------- the part

object RecordsPart : OutPart {
    @Volatile private var dir: File? = null
    private var lastRead = 0L

    override fun init(app: Context) {
        val d = File(app.filesDir, "records")
        dir = d
        val sheets = RecordsWork.sheets(d)
        Out.set {
            it.copy(records = it.records.copy(
                ready = true, typedBp = Recs.readBp(d), labs = Recs.readLabs(d), routines = Recs.readRoutines(d), made = sheets,
            ))
        }
        RecordsWork.readHc(app)
        lastRead = System.currentTimeMillis()
        RecordsWork.arm(app)
    }

    /** Health Connect's blood pressure again at most once an hour while the app runs. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastRead < 3_600_000L) return
        lastRead = now
        Out.app()?.let { RecordsWork.readHc(it) }
    }

    override fun alarm(app: Context, i: Intent): Boolean = RecordsWork.alarm(app, i)

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && c.key == Recs.REMIND_KEY) { Out.app()?.let { RecordsWork.arm(it) }; return }
        if (c !is OutCmd.Records) return
        val d = dir
        val r = Out.state.records
        when (val x = c.c) {
            RecordsCmd.Cleared -> {
                lastRead = 0L
                Out.set { it.copy(records = RecordsUi(ready = true)) }
                Out.app()?.let { RecordsWork.arm(it) }
            }
            is RecordsCmd.AddBp -> {
                val l = (r.typedBp.filter { it.t != x.r.t } + x.r.copy(src = null)).sortedBy { it.t }
                Out.set { it.copy(records = it.records.copy(typedBp = l)) }
                d?.let { Recs.writeBp(it, l) }
            }
            is RecordsCmd.DeleteBp -> {
                val l = r.typedBp.filter { it.t != x.t }
                Out.set { it.copy(records = it.records.copy(typedBp = l)) }
                d?.let { Recs.writeBp(it, l) }
            }
            RecordsCmd.Refresh -> { lastRead = System.currentTimeMillis(); Out.app()?.let { RecordsWork.readHc(it) } }
            RecordsCmd.StartRoutine -> {
                val today = LocalDate.now()
                val l = (r.routines.filter { it != today } + today).sorted()
                Out.set { it.copy(records = it.records.copy(routines = l)) }
                d?.let { Recs.writeRoutines(it, l) }
                Out.app()?.let { RecordsWork.arm(it) }
            }
            RecordsCmd.StopRoutine -> {
                val run = Recs.running(r.routines, LocalDate.now()) ?: return
                val l = r.routines - run
                Out.set { it.copy(records = it.records.copy(routines = l)) }
                d?.let { Recs.writeRoutines(it, l) }
                Out.app()?.let { RecordsWork.arm(it) }
            }
            is RecordsCmd.AddLab -> {
                val l = (r.labs + x.e).sortedWith(compareBy({ it.date }, { it.added }))
                Out.set { it.copy(records = it.records.copy(labs = l)) }
                d?.let { Recs.writeLabs(it, l) }
            }
            is RecordsCmd.DeleteLab -> {
                val l = r.labs.filter { it.added != x.added }
                Out.set { it.copy(records = it.records.copy(labs = l)) }
                d?.let { Recs.writeLabs(it, l) }
            }
            is RecordsCmd.Prepare -> RecordsWork.prepare(x.from, x.to)
            is RecordsCmd.Make -> { val a = Out.app() ?: return; if (d != null) RecordsWork.make(a, d, x.from, x.to) }
            is RecordsCmd.Resend -> if (d != null) RecordsWork.resend(d, x.name)
        }
    }
}
