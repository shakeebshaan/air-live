package app.small.airlive

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Air Live 5.1.2 part 2, "Where Air Live's power went" (user ask, 14 Dec 2026, their phone's battery page for Air Live 5.1: 25 % of
 * the phone's use in 24 h, 353 mAh in the background over 1 h 46 min, 94 mAh on screen over 9 min). Air Live keeps its own
 * account of what it switches on, on this phone only (14 days, no place in it): each part's on and off (wake locks, location,
 * Bluetooth, sensors, foreground services), each job and receiver run, Wi-Fi scans asked, GPS fixes and band packets
 * received, the process's CPU time and network bytes, and the battery's own readings (current, charge counter, level) at
 * each part's start and stop and 30 s after, with the screen off and the phone unplugged: so each part gets a measured mA on
 * their phone, not a model. This file is the pure part (JVM tests: PowerTest): the log line, the parts' names and the 24 h
 * report the Battery use page and its Share read. The phone side: PowerAndroid.kt; the page: ClearPower.kt.
 */

/** What a power log line says. */
enum class PwrEv(val code: String) {
    /** A part switched on / off ([PwrEvent.r] = the battery then). */
    ON("on"), OFF("off"),
    /** A job, receiver or one-off call ran [PwrEvent.n] ms. */
    RUN("run"),
    /** [PwrEvent.n] things counted since the last line (Wi-Fi scans asked, GPS fixes, band packets). */
    COUNT("n"),
    /** A battery reading: [PwrEvent.n] = 1 / 2 the follow-up 30 s after [PwrEvent.part] went on / off, 0 = a plain one. */
    READ("rd"),
    /** The process's CPU time so far ([PwrEvent.n] ms) and the app's network bytes since the phone started ([PwrEvent.m]). */
    CPU("cpu"),
    /** Air Live's process started (what was on in the last one ended with it, except the still fixes Play services keeps). */
    PROC("proc"),
    /** The phone restarted (everything ended). */
    BOOT("boot"),
    /** The screen went on (n = 1) or off (n = 0). */
    SCREEN("scr"),
    /** Frames drawn on screen ([PwrEvent.n]) and their time together ([PwrEvent.m] µs). */
    FRAMES("frm"),
    /** [PwrEvent.n] ms on one screen of the app ([PwrEvent.part] = its name). */
    PAGE("pg");

    companion object { fun of(s: String): PwrEv? = entries.firstOrNull { it.code == s } }
}

/**
 * One battery reading: the current as the phone gives it ([cur]: µA or mA, either sign; null = not given), the charge
 * counter ([uah], µAh; null = not given), the level ([pct]), plugged in, screen on.
 */
data class PwrRead(val cur: Long?, val uah: Long?, val pct: Int?, val plugged: Boolean, val screen: Boolean)

/** One line of the power log ("powerlog.csv"). */
data class PwrEvent(val t: Long, val ev: PwrEv, val part: String = "", val n: Long = 0, val m: Long = 0, val r: PwrRead? = null) {
    fun line(): String = listOf(
        t, ev.code, part.replace(',', ' '), n, m, r?.cur ?: "", r?.uah ?: "", r?.pct ?: "",
        r?.let { if (it.plugged) 1 else 0 } ?: "", r?.let { if (it.screen) 1 else 0 } ?: "",
    ).joinToString(",")

    companion object {
        fun parse(s: String): PwrEvent? {
            val p = s.trim().split(',')
            if (p.size < 10) return null
            val t = p[0].toLongOrNull() ?: return null
            val ev = PwrEv.of(p[1]) ?: return null
            val r = if (p[8].isEmpty() && p[9].isEmpty()) null
                else PwrRead(p[5].toLongOrNull(), p[6].toLongOrNull()?.takeIf { it > 0 }, p[7].toIntOrNull()?.takeIf { it in 0..100 }, p[8] == "1", p[9] == "1")
            return PwrEvent(t, ev, p[2], p[3].toLongOrNull() ?: 0, p[4].toLongOrNull() ?: 0, r)
        }
    }
}

/** The groups the page names. */
enum class PwrGroup(val label: String) {
    WAKE("CPU kept awake"), LOCATION("Location"), BLUETOOTH("Bluetooth"), WIFI("Wi-Fi"), SENSORS("Sensors"),
    SERVICES("Running in the background"), JOBS("Jobs and alarms"),
    /** 5.1.3: the budget, heat and battery guards (time only: they cost nothing, they show when Air Live stepped down). */
    GUARDS("Battery and heat guards"),
    OTHER("Other"),
}

/** Every part Air Live logs: its key in the log, the page's words and its group. */
object PwrPart {
    const val WAKE_RECORD = "wake.record"
    const val WAKE_GAUGES = "wake.gauges"
    /** Round 7 C-165: a circuit held with the screen off (BurnCtl, to its cap). */
    const val WAKE_CIRCUIT = "wake.circuit"
    const val GPS_APP = "gps.app"
    const val NETLOC_APP = "netloc.app"
    const val GPS_TRAIL = "gps.trail"
    /** 5.1.3: GPS with no Air Live screen open (Heat.kt LocMode.LOW / LOWEST), the recording's and the trail's. */
    const val GPS_LOW = "gps.low"
    const val GPS_LOWEST = "gps.lowest"
    const val TRAIL_LOW = "gps.trail.low"
    const val TRAIL_LOWEST = "gps.trail.lowest"
    /** 5.1.3: an hour over the 1 % budget stepped Air Live down; the phone warm (lowest location, motion off); hot (stops). */
    const val GUARD_BUDGET = "guard.budget"
    const val GUARD_WARM = "guard.warm"
    const val GUARD_HOT = "guard.hot"
    const val LOC_STILL = "loc.still"
    const val LOC_NOW = "loc.now"
    const val GPS_STRIDE = "gps.stride"
    const val FIX_APP = "fix.app"
    const val FIX_TRAIL = "fix.trail"
    const val BT_BAND = "bt.band"
    const val BT_PACKETS = "bt.packets"
    const val SCAN_BAND = "scan.band"
    const val SCAN_CROWD = "scan.crowd"
    const val SCAN_STRAP = "scan.strap"
    const val SCAN_FIND = "scan.find"
    const val SCAN_REPEATER = "scan.repeater"
    const val WIFI_ROOMS = "wifi.rooms"
    const val WIFI_ROOMS_BG = "wifi.rooms.bg"
    const val WIFI_RESULTS = "wifi.results"
    const val SENS_STEPS = "sensor.steps"
    const val SENS_BED = "sensor.bed"
    const val SENS_BARO_TRAIL = "sensor.baro.trail"
    const val SENS_BARO_REC = "sensor.baro.record"
    const val SENS_CLIMB = "sensor.climb"
    const val SENS_COUNTER = "sensor.counter"
    const val SENS_EFFORT = "sensor.effort"
    const val SENS_LIGHT_BEDROOM = "sensor.light.bedroom"
    const val FGS_RECORD = "fgs.record"
    const val FGS_TRAIL = "fgs.trail"
    const val FGS_BEDROOM = "fgs.bedroom"
    const val JOB_CHECK = "job.check"
    const val JOB_FILL = "job.fill"
    const val JOB_BACKUP = "job.backup"
    const val JOB_EXPORT = "job.export"
    const val JOB_PUSH = "job.push"
    const val RCV_DOING = "rcv.doing"
    const val RCV_STILL = "rcv.still"
    const val RCV_DAILY = "rcv.daily"
    const val RCV_NUDGE = "rcv.nudge"
    const val RCV_PING = "rcv.ping"
    /** 5.2 line only (row 7's Wi-Fi place log): each Wi-Fi join Android reports. */
    const val RCV_WIFI = "rcv.wifi"

    /** What started the record service (the part is "fgs.record/<why>"). */
    const val WHY_YOU = "you"
    const val WHY_SELF = "self"
    const val WHY_TEST = "test"
    const val WHY_BED = "bed"
    const val WHY_HOLD = "hold"

    private val words = mapOf(
        WAKE_RECORD to "CPU kept awake for one-second rows (recording, heart test, bed motion)",
        WAKE_GAUGES to "CPU kept awake for a pressure reading",
        WAKE_CIRCUIT to "CPU kept awake for a circuit with the screen off (to its cap)",
        GPS_APP to "GPS in Air Live (recording, map, tests)",
        NETLOC_APP to "Network location in Air Live",
        GPS_TRAIL to "Trail GPS while you move",
        GPS_LOW to "GPS in Air Live, low power (every 10 s, handed over every 2 min)",
        GPS_LOWEST to "GPS in Air Live, lowest (every 30 s, handed over every 2 min)",
        TRAIL_LOW to "Trail GPS, low power (every 10 s, handed over every 2 min)",
        TRAIL_LOWEST to "Trail GPS, lowest (every 30 s, handed over every 2 min)",
        GUARD_BUDGET to "Stepped down: an hour went over 1 % of the battery",
        GUARD_WARM to "Phone warm: lowest location, motion off",
        GUARD_HOT to "Phone hot: the trail and recordings by themselves stopped",
        LOC_STILL to "Still fixes (low power, every 15 min)",
        LOC_NOW to "Current-place requests",
        GPS_STRIDE to "Stride walk GPS",
        FIX_APP to "GPS fixes received (Air Live)",
        FIX_TRAIL to "GPS fixes received (trail)",
        BT_BAND to "Band link (Bluetooth)",
        BT_PACKETS to "Band packets received",
        SCAN_BAND to "Bluetooth scan: find the band",
        SCAN_CROWD to "Bluetooth scan: devices around (PHONE page)",
        SCAN_STRAP to "Bluetooth scan: find a strap",
        SCAN_FIND to "Bluetooth scan: find my band",
        SCAN_REPEATER to "Bluetooth scan: repeater",
        WIFI_ROOMS to "Wi-Fi scans asked: rooms (on screen)",
        WIFI_ROOMS_BG to "Wi-Fi scans asked: rooms (background)",
        WIFI_RESULTS to "Wi-Fi scan results read",
        SENS_STEPS to "Step sensors (Air Live open, recording or held)",
        SENS_BED to "Bed motion (accelerometer)",
        SENS_BARO_TRAIL to "Pressure sensor: trail",
        SENS_BARO_REC to "Pressure sensor: recording",
        SENS_CLIMB to "Pressure sensor: stairs and lifts",
        SENS_COUNTER to "Step counter reads (15-minute check)",
        SENS_EFFORT to "Accelerometer: effort",
        SENS_LIGHT_BEDROOM to "Light sensor: bedroom check",
        FGS_TRAIL to "Trail service",
        FGS_BEDROOM to "Bedroom check service",
        JOB_CHECK to "15-minute check",
        JOB_FILL to "History fill job",
        JOB_BACKUP to "Backup job",
        JOB_EXPORT to "Export job",
        JOB_PUSH to "Push job",
        RCV_DOING to "Activity changes (Play services)",
        RCV_STILL to "Still fix arrivals",
        RCV_DAILY to "Daily alarms",
        RCV_NUDGE to "Reminder alarms",
        RCV_PING to "Smart reminder alarms",
        RCV_WIFI to "Wi-Fi joins (Wi-Fi places)",
    )

    private val why = mapOf(WHY_YOU to "you", WHY_SELF to "Record by itself", WHY_TEST to "a heart test", WHY_BED to "bed motion", WHY_HOLD to "a hold outside the app")

    fun label(key: String): String {
        words[key]?.let { return it }
        if (key.startsWith("$FGS_RECORD/")) return "Record service, started by ${why[key.substringAfter('/')] ?: key.substringAfter('/')}"
        if (key == FGS_RECORD) return "Record service"
        return key
    }

    fun group(key: String): PwrGroup = when {
        key.startsWith("wake.") -> PwrGroup.WAKE
        key.startsWith("gps.") || key.startsWith("netloc.") || key.startsWith("loc.") || key.startsWith("fix.") -> PwrGroup.LOCATION
        key.startsWith("bt.") || key.startsWith("scan.") -> PwrGroup.BLUETOOTH
        key.startsWith("wifi.") -> PwrGroup.WIFI
        key.startsWith("sensor.") -> PwrGroup.SENSORS
        key.startsWith("fgs.") -> PwrGroup.SERVICES
        key.startsWith("job.") || key.startsWith("rcv.") -> PwrGroup.JOBS
        key.startsWith("guard.") -> PwrGroup.GUARDS
        else -> PwrGroup.OTHER
    }

    /** A part Play services keeps when Air Live's process ends (the still fixes): only a restart or its own off ends it. */
    fun outlivesProcess(key: String): Boolean = key == LOC_STILL

    /** Counted things (no on-time of their own). */
    fun counted(key: String): Boolean = key.startsWith("fix.") || key == BT_PACKETS || key.startsWith("wifi.")
}

/** How a part's mA was found: its starts and stops (current before vs 30 s after), hours with it on vs off (charge counter), or not (time only). */
enum class PwrHow { STEP, AVERAGE, TIME }

/** One part over the report's window. */
data class PwrUse(
    val part: String,
    val onMs: Long,
    val offScreenMs: Long,
    val runs: Int,
    val count: Long,
    val stepMa: Double?,
    val samples: Int,
    val how: PwrHow,
) {
    /** Measured mAh: on-time times the measured step (time only = null). */
    val mah: Double? get() = stepMa?.let { it.coerceAtLeast(0.0) * onMs / 3_600_000.0 }
}

/** The battery's fall by screen state (% an hour), from level readings on battery. */
data class PwrBatt(val offH: Double, val offPctH: Double?, val onH: Double, val onPctH: Double?)

/** What the Battery use page shows: the last 24 hours. */
data class PwrReport(
    val from: Long,
    val to: Long,
    val parts: List<PwrUse>,
    val cpuOffMs: Long,
    val cpuOnMs: Long,
    val netBytes: Long,
    val batt: PwrBatt,
    val frames: Long,
    val frameMs: Double?,
    val pages: List<Pair<String, Long>>,
    /** How this phone gives its current: "µA" or "mA" (null = no current readings on battery yet). */
    val unit: String?,
    val readings: Int,
) {
    /**
     * The measured parts together (null = none measured yet). A wake lock's average is left out: it holds everything that ran
     * while it was held, the parts above it too.
     */
    val totalMah: Double? get() = parts.filter { it.how == PwrHow.STEP }.mapNotNull { it.mah }.takeIf { it.isNotEmpty() }?.sum()
    val top: PwrUse? get() = parts.firstOrNull { (it.mah ?: 0.0) > 0.0 } ?: parts.firstOrNull { it.onMs > 0 }
}

object PowerMath {
    const val KEEP_MS = 14 * 86_400_000L
    const val DAY_MS = 86_400_000L
    /** The follow-up reading: 30 s after a part's start or stop; one that came 20 s to 2 min after counts. */
    const val FOLLOW_MS = 30_000L
    const val FOLLOW_MIN_MS = 20_000L
    const val FOLLOW_MAX_MS = 120_000L
    /** The phone side takes a follow-up only up to 5 s before the last that counts (its clock and the log's may differ a little). */
    const val FOLLOW_LAST_MS = FOLLOW_MAX_MS - 5_000L

    /** A follow-up reading [ageMs] after its change (the clock that counts sleep too): null = not yet, true = take it now, false = too late. */
    fun followDue(ageMs: Long): Boolean? = when {
        ageMs < FOLLOW_MIN_MS -> null
        else -> ageMs <= FOLLOW_LAST_MS
    }
    /** Charge-counter stretches: 5 min to 3 h between two readings, an hour on each side before a part's average counts. */
    const val STRETCH_MIN_MS = 5 * 60_000L
    const val STRETCH_MAX_MS = 3 * 3_600_000L
    const val AVG_MIN_H = 1.0

    /** Lines older than 14 days go (once a day). */
    fun prune(all: List<PwrEvent>, now: Long): List<PwrEvent> = all.filter { it.t >= now - KEEP_MS }

    // ------------------------------------------------------------------------------------------------ current units

    /**
     * How this phone gives its current, from its readings on battery: a typical size of 2,000 or more is µA (2 mA would be
     * too little for a running phone), under that mA; the sign most readings carry is a drain (most phones give it
     * negative, some positive). Null = no reading on battery yet.
     */
    fun scale(reads: List<PwrRead>): Pair<Double, Double>? {
        val v = reads.filter { !it.plugged }.mapNotNull { it.cur }.filter { it != 0L }
        if (v.isEmpty()) return null
        val toMa = if (median(v.map { abs(it).toDouble() })!! >= 2_000.0) 1 / 1000.0 else 1.0
        val sign = if (v.count { it < 0 } >= v.count { it > 0 }) -1.0 else 1.0
        return toMa to sign
    }

    fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    // ------------------------------------------------------------------------------------------------ on-time

    /** Each part's on spans: ON to OFF; a process start ends what its last process had on (at that process's last line). */
    fun spans(events: List<PwrEvent>, now: Long): Map<String, List<LongRange>> {
        val out = HashMap<String, MutableList<LongRange>>()
        val open = LinkedHashMap<String, Long>()
        var last = Long.MIN_VALUE
        fun close(p: String, a: Long, b: Long) { out.getOrPut(p) { ArrayList() }.add(a..maxOf(a, b)) }
        for (e in events.sortedBy { it.t }) {
            when (e.ev) {
                PwrEv.ON -> if (e.part !in open) open[e.part] = e.t
                PwrEv.OFF -> open.remove(e.part)?.let { close(e.part, it, e.t) }
                PwrEv.PROC -> open.keys.filter { !PwrPart.outlivesProcess(it) }.forEach { p -> close(p, open.remove(p)!!, last) }
                PwrEv.BOOT -> { open.forEach { (p, a) -> close(p, a, last) }; open.clear() }
                else -> {}
            }
            last = e.t
        }
        open.forEach { (p, a) -> close(p, a, maxOf(now, a)) }
        return out
    }

    /** The screen's state over time: (from, on) steps from the screen lines and every reading's screen flag. */
    fun screen(events: List<PwrEvent>): List<Pair<Long, Boolean>> {
        val pts = events.mapNotNull { e ->
            when {
                e.ev == PwrEv.SCREEN -> e.t to (e.n == 1L)
                e.r != null -> e.t to e.r.screen
                else -> null
            }
        }.sortedBy { it.first }
        val out = ArrayList<Pair<Long, Boolean>>()
        for (p in pts) if (out.isEmpty() || out.last().second != p.second) out += p
        return out
    }

    /** Milliseconds of [a]..[b] with the screen on (before the first known state: off). */
    fun screenOnMs(steps: List<Pair<Long, Boolean>>, a: Long, b: Long): Long {
        if (b <= a) return 0
        var on = 0L
        for (i in steps.indices) {
            if (!steps[i].second) continue
            val s = maxOf(steps[i].first, a)
            val e = minOf(steps.getOrNull(i + 1)?.first ?: Long.MAX_VALUE, b)
            if (e > s) on += e - s
        }
        return on
    }

    private fun overlap(r: LongRange, a: Long, b: Long): Long = (minOf(r.last, b) - maxOf(r.first, a)).coerceAtLeast(0)

    // ------------------------------------------------------------------------------------------------ measured steps

    /**
     * A part's measured mA from its starts and stops: the reading at the change and the follow-up 30 s later, both with the
     * screen off and on battery, with nothing else starting, stopping or running in the 30 s before or in between; the change
     * in drain (a stop counts the other way round). The median of these. Wake locks are left out (the CPU is awake at both
     * readings).
     */
    fun steps(events: List<PwrEvent>, scale: Pair<Double, Double>?): Map<String, List<Double>> {
        if (scale == null) return emptyMap()
        val (toMa, sign) = scale
        fun drain(v: Long) = v * toMa * sign
        val sorted = events.sortedBy { it.t }
        val out = HashMap<String, MutableList<Double>>()
        for ((i, e) in sorted.withIndex()) {
            if (e.ev != PwrEv.ON && e.ev != PwrEv.OFF) continue
            if (PwrPart.group(e.part) == PwrGroup.WAKE) continue
            val a = e.r ?: continue
            if (a.cur == null || a.plugged || a.screen) continue
            // something else changed just before: the current at the change may still be settling (review)
            if (changedBefore(sorted, i, e.t - FOLLOW_MS)) continue
            val kind = if (e.ev == PwrEv.ON) 1L else 2L
            var j = i + 1
            var f: PwrEvent? = null
            while (j < sorted.size && sorted[j].t <= e.t + FOLLOW_MAX_MS) {
                val x = sorted[j]
                if (x.ev == PwrEv.READ && x.part == e.part && x.n == kind) { f = x; break }
                // something else changed in between: not a clean step
                if (changes(x)) break
                j++
            }
            val b = f?.r ?: continue
            if (f.t - e.t < FOLLOW_MIN_MS || b.cur == null || b.plugged || b.screen) continue
            val d = drain(b.cur) - drain(a.cur)
            out.getOrPut(e.part) { ArrayList() }.add(if (e.ev == PwrEv.ON) d else -d)
        }
        return out
    }

    private fun changes(x: PwrEvent) = x.ev == PwrEv.ON || x.ev == PwrEv.OFF || x.ev == PwrEv.RUN || x.ev == PwrEv.SCREEN || x.ev == PwrEv.PROC || x.ev == PwrEv.BOOT

    /** Another change from [since] up to line [i] (same-time lines included, whichever came first in the file). */
    private fun changedBefore(sorted: List<PwrEvent>, i: Int, since: Long): Boolean {
        var k = i - 1
        while (k >= 0 && sorted[k].t >= since) { if (changes(sorted[k])) return true; k-- }
        k = i + 1
        while (k < sorted.size && sorted[k].t == sorted[i].t) { if (changes(sorted[k])) return true; k++ }
        return false
    }

    /**
     * A part's measured mA from the charge counter: stretches between two readings in a row (5 min to 3 h, on battery and
     * the screen off all along, no charge gained), with the part on all along vs off all along; the drain of each side = its
     * fall over its time; an hour each side first. Returns (mA, hours on) or null.
     */
    fun average(events: List<PwrEvent>, part: List<LongRange>, scr: List<Pair<Long, Boolean>>): Pair<Double, Double>? {
        val rd = events.filter { it.r?.uah != null }.sortedBy { it.t }
        var onFall = 0.0; var onH = 0.0; var offFall = 0.0; var offH = 0.0
        for ((a, b) in rd.zipWithNext()) {
            val dt = b.t - a.t
            val ra = a.r!!; val rb = b.r!!
            if (dt < STRETCH_MIN_MS || dt > STRETCH_MAX_MS || ra.plugged || rb.plugged || ra.screen || rb.screen) continue
            if (rb.uah!! > ra.uah!!) continue
            if (screenOnMs(scr, a.t, b.t) > 0) continue
            val cover = part.sumOf { overlap(it, a.t, b.t) }
            val h = dt / 3_600_000.0
            val fall = (ra.uah - rb.uah) / 1000.0
            when {
                cover >= dt * 95 / 100 -> { onFall += fall; onH += h }
                cover == 0L -> { offFall += fall; offH += h }
            }
        }
        if (onH < AVG_MIN_H || offH < AVG_MIN_H) return null
        return (onFall / onH - offFall / offH) to onH
    }

    // ------------------------------------------------------------------------------------------------ the report

    /** The last 24 hours (or [from]..[to]) of the log: every part ranked, CPU, network, battery, frames and screens. */
    fun report(events: List<PwrEvent>, to: Long, from: Long = to - DAY_MS): PwrReport {
        val ev = events.sortedBy { it.t }
        val scr = screen(ev)
        val sp = spans(ev, to)
        val reads = ev.mapNotNull { it.r }
        val sc = scale(reads)
        val st = steps(ev.filter { it.t >= from - KEEP_MS }, sc)
        val inWin = ev.filter { it.t in from..to }
        val runs = inWin.filter { it.ev == PwrEv.RUN }.groupBy { it.part }
        val counts = inWin.filter { it.ev == PwrEv.COUNT }.groupBy { it.part }.mapValues { (_, l) -> l.sumOf { it.n } }
        val keys = (sp.keys + runs.keys + counts.keys).toSet()
        val parts = keys.mapNotNull { k ->
            val spans = sp[k].orEmpty()
            var on = 0L; var off = 0L
            for (r in spans) {
                val a = maxOf(r.first, from); val b = minOf(r.last, to)
                if (b <= a) continue
                on += b - a
                off += (b - a) - screenOnMs(scr, a, b)
            }
            val rl = runs[k].orEmpty()
            val runMs = rl.sumOf { it.n }
            val n = counts[k] ?: 0L
            if (on == 0L && rl.isEmpty() && n == 0L) return@mapNotNull null
            // a job's on-time is its run time
            val onAll = on + runMs
            val offAll = off + rl.sumOf { e -> if (screenOnMs(scr, e.t - e.n, e.t) > 0) 0L else e.n }
            // a wake lock has no step (the CPU is awake at both readings): its hours on vs off instead (review: only for wake
            // locks, the others' averages would count their neighbours too)
            val s = st[k].orEmpty()
            val avg = if (s.isEmpty() && spans.isNotEmpty() && PwrPart.group(k) == PwrGroup.WAKE) average(ev, spans, scr) else null
            val (ma, how, samples) = when {
                s.isNotEmpty() -> Triple(median(s), PwrHow.STEP, s.size)
                avg != null -> Triple(avg.first, PwrHow.AVERAGE, 0)
                else -> Triple(null, PwrHow.TIME, 0)
            }
            PwrUse(k, onAll, offAll, rl.size, n, ma, samples, how)
        }.sortedWith(compareByDescending<PwrUse> { it.mah ?: -1.0 }.thenByDescending { it.onMs }.thenByDescending { it.count })
        // CPU and network: deltas between CPU lines of one process, split by the screen's state over each gap
        var cpuOn = 0.0; var cpuOff = 0.0; var net = 0L
        val cpu = ev.filter { it.ev == PwrEv.CPU || it.ev == PwrEv.PROC || it.ev == PwrEv.BOOT }
        for ((a, b) in cpu.zipWithNext()) {
            if (a.ev != PwrEv.CPU || b.ev != PwrEv.CPU || b.t <= from || a.t >= to) continue
            val dt = (b.t - a.t).coerceAtLeast(1)
            val d = b.n - a.n
            if (d >= 0) {
                val onFrac = screenOnMs(scr, a.t, b.t).toDouble() / dt
                cpuOn += d * onFrac; cpuOff += d * (1 - onFrac)
            }
            val dn = b.m - a.m
            if (dn > 0) net += dn
        }
        val frames = inWin.filter { it.ev == PwrEv.FRAMES }
        val fN = frames.sumOf { it.n }
        val fUs = frames.sumOf { it.m }
        val pages = inWin.filter { it.ev == PwrEv.PAGE }.groupBy { it.part }.mapValues { (_, l) -> l.sumOf { it.n } }
            .toList().sortedByDescending { it.second }
        return PwrReport(
            from, to, parts, cpuOff.roundToInt().toLong(), cpuOn.roundToInt().toLong(), net, batt(ev, from, to, scr),
            fN, if (fN > 0) fUs / 1000.0 / fN else null, pages,
            sc?.let { if (it.first < 1.0) "µA" else "mA" }, reads.count { !it.plugged && it.cur != null },
        )
    }

    /** The battery's fall by screen state: level readings in a row, on battery, the same screen state all along, up to 3 h apart. */
    fun batt(ev: List<PwrEvent>, from: Long, to: Long, scr: List<Pair<Long, Boolean>>): PwrBatt {
        val rd = ev.filter { it.t in from..to && it.r?.pct != null }
        var offFall = 0.0; var offH = 0.0; var onFall = 0.0; var onH = 0.0
        for ((a, b) in rd.zipWithNext()) {
            val dt = b.t - a.t
            val ra = a.r!!; val rb = b.r!!
            if (dt <= 0 || dt > STRETCH_MAX_MS || ra.plugged || rb.plugged || rb.pct!! > ra.pct!!) continue
            val on = screenOnMs(scr, a.t, b.t)
            val h = dt / 3_600_000.0
            when (on) {
                0L -> { offFall += ra.pct - rb.pct; offH += h }
                dt -> { onFall += ra.pct - rb.pct; onH += h }
            }
        }
        return PwrBatt(offH, if (offH >= 0.25) offFall / offH else null, onH, if (onH >= 0.25) onFall / onH else null)
    }

    /** Each hour's on-time per part (screen off, screen on), its runs and counts: the Share's table. */
    data class Hour(val hour: Long, val part: String, val offMs: Long, val onMs: Long, val runs: Int, val count: Long)

    fun hourly(events: List<PwrEvent>, from: Long, to: Long): List<Hour> {
        val ev = events.sortedBy { it.t }
        val scr = screen(ev)
        val sp = spans(ev, to)
        val out = ArrayList<Hour>()
        var h = from - Math.floorMod(from, 3_600_000L)
        while (h < to) {
            val e = h + 3_600_000L
            val keys = sortedSetOf<String>()
            val m = HashMap<String, LongArray>()
            for ((k, l) in sp) for (r in l) {
                val a = maxOf(r.first, h, from); val b = minOf(r.last, e, to)
                if (b <= a) continue
                val on = screenOnMs(scr, a, b)
                val v = m.getOrPut(k) { LongArray(4) }
                v[0] += (b - a) - on; v[1] += on
                keys += k
            }
            for (x in ev) {
                if (x.t < h || x.t >= e || x.t < from || x.t > to) continue
                if (x.ev == PwrEv.RUN) { m.getOrPut(x.part) { LongArray(4) }[2]++; keys += x.part }
                if (x.ev == PwrEv.COUNT) { m.getOrPut(x.part) { LongArray(4) }[3] += x.n; keys += x.part }
            }
            for (k in keys) m[k]?.let { v -> out += Hour(h, k, v[0], v[1], v[2].toInt(), v[3]) }
            h = e
        }
        return out
    }
}

/** The page's and the Share's words. */
object PwrWords {
    fun mins(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            else -> Fmt.dur((s / 60).toInt()).replace(' ', ' ')
        }
    }

    fun mah(v: Double): String = if (v < 10) String.format(Locale.US, "%.1f mAh", v) else "${v.roundToInt()} mAh"

    /** A part's row: on-time (screen off), runs or counts, how its mA was found. */
    fun sub(u: PwrUse): String = listOfNotNull(
        if (u.onMs > 0) "${mins(u.onMs)} on" + (if (u.offScreenMs > 0 && u.offScreenMs < u.onMs) ", ${mins(u.offScreenMs)} with the screen off" else if (u.offScreenMs >= u.onMs) ", screen off" else "") else null,
        if (u.runs > 0) "${u.runs} run${if (u.runs == 1) "" else "s"}" else null,
        // a counted thing alone: its number is the row's value already
        if (u.count > 0 && (u.onMs > 0 || u.runs > 0)) Fmt.count(u.count) else null,
        when (u.how) {
            PwrHow.STEP -> "${Fmt.num(u.stepMa!!, if (abs(u.stepMa) < 10) 1 else 0)} mA measured at ${u.samples} ${if (u.samples == 1) "start or stop" else "starts or stops"}"
            PwrHow.AVERAGE -> "${Fmt.num(u.stepMa!!, if (abs(u.stepMa) < 10) 1 else 0)} mA more on average than with it off, with all it kept running (not in the total)"
            PwrHow.TIME -> if (PwrPart.counted(u.part)) null else "time only"
        },
    ).joinToString(" · ")

    fun value(u: PwrUse): String = u.mah?.let { mah(it) } ?: if (u.onMs > 0) mins(u.onMs) else Fmt.count(u.count)

    /** The AUTO RECORD block's line (null = nothing logged yet). */
    fun blockLine(r: PwrReport?): String? {
        r ?: return null
        val top = r.top ?: return null
        val total = r.totalMah
        return if (total != null && total > 0) "Battery, last 24 h: ${mah(total)} measured, most: ${PwrPart.label(top.part)}"
        else "Battery, last 24 h: most time on ${PwrPart.label(top.part)} (${mins(top.onMs)}); mA once measured"
    }

    fun battLine(b: PwrBatt): String? {
        val l = listOfNotNull(
            b.offPctH?.let { "screen off ${Fmt.num(it, 1)} % an hour over ${Fmt.num(b.offH, 1)} h" },
            b.onPctH?.let { "screen on ${Fmt.num(it, 1)} % an hour over ${Fmt.num(b.onH, 1)} h" },
        )
        return l.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun bytes(n: Long): String = when {
        n < 1_000_000 -> "${Fmt.count(n / 1000.0)} kB"
        else -> "${Fmt.num(n / 1_000_000.0, 1)} MB"
    }

    /** The Share's text: the page in plain lines (no place, no account; the phone's make and Android version only). */
    fun text(r: PwrReport, android: Int?, phone: String, zone: ZoneId): String {
        val hm = { t: Long -> Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime()) }
        val b = StringBuilder()
        b.append("Air Live battery use, last 24 h (${Fmt.date(Instant.ofEpochMilli(r.from).atZone(zone).toLocalDate())} ${hm(r.from)} to ${hm(r.to)}), $phone\n")
        b.append("Measured parts together: ${r.totalMah?.let { mah(it) } ?: "none measured yet"}")
        android?.let { b.append(" · Android's figure: $it mAh") }
        b.append("\n")
        for ((i, u) in r.parts.withIndex()) b.append("${i + 1}. ${PwrPart.label(u.part)}: ${value(u)} (${sub(u)})\n")
        b.append("CPU: ${mins(r.cpuOffMs)} with the screen off, ${mins(r.cpuOnMs)} on · network ${bytes(r.netBytes)}\n")
        battLine(r.batt)?.let { b.append("Battery: $it\n") }
        if (r.frames > 0) b.append("On screen: ${Fmt.count(r.frames)} frames, ${Fmt.num(r.frameMs ?: 0.0, 1)} ms each on average\n")
        if (r.pages.isNotEmpty()) b.append("Screens: " + r.pages.take(8).joinToString(", ") { "${it.first} ${mins(it.second)}" } + "\n")
        b.append("Current readings on battery: ${r.readings}${r.unit?.let { " (this phone gives $it)" } ?: ""}\n")
        return b.toString()
    }

    /** The Share's CSV: each hour's parts, then the raw log (times in the phone's zone). */
    fun csv(events: List<PwrEvent>, from: Long, to: Long, zone: ZoneId): String {
        val iso = { t: Long -> Instant.ofEpochMilli(t).atZone(zone).toLocalDateTime().toString() }
        val b = StringBuilder("hour,part,on_ms_screen_off,on_ms_screen_on,runs,count\n")
        for (h in PowerMath.hourly(events, from, to)) b.append("${iso(h.hour)},${h.part},${h.offMs},${h.onMs},${h.runs},${h.count}\n")
        b.append("\ntime,event,part,n,m,current,charge_uah,level,plugged,screen\n")
        for (e in events.sortedBy { it.t }) b.append(iso(e.t)).append(',').append(e.line().substringAfter(',')).append('\n')
        return b.toString()
    }
}

/** The Battery use page's state: the last 24 h report and the figure Android shows, typed in. */
data class PwrUi(
    val report: PwrReport? = null,
    val android: Int? = null,
    val androidAt: Long? = null,
    /** 5.1.3: each hour of the last 24 (screen off) against the 1 % budget, oldest first. */
    val hours: List<PwrHour> = emptyList(),
    /** 5.1.3: the battery's capacity from its charge counter (null = not given: 5,000 mAh assumed). */
    val capMah: Int? = null,
)

/**
 * 5.1.2 part 2, a cut the code proves: a recording (or a screen that shows the location) asked GPS and network location at
 * once a second for as long as it ran, and network location keeps asking for Wi-Fi scans and cell lookups. Network location
 * now runs only until GPS delivers (two fixes in a row under 15 s apart, so one stray fix does not switch it off and on), and
 * again once GPS has been quiet for 15 s (indoors, a tunnel).
 */
object LocPlan {
    const val NET_BACK_MS = 15_000L

    /**
     * Network location wanted now? [gps] = GPS was asked for; [lastGpsAt] and [prevGpsAt] = its newest two fixes (0 = none),
     * same clock as [now].
     */
    fun wantNetwork(gps: Boolean, lastGpsAt: Long, prevGpsAt: Long, now: Long): Boolean =
        !gps || lastGpsAt == 0L || prevGpsAt == 0L || lastGpsAt - prevGpsAt >= NET_BACK_MS || now - lastGpsAt >= NET_BACK_MS
}

/**
 * 5.1.2 part 2, a cut: bed motion read the accelerometer 5 times a second under a CPU lock all night. The wake-up
 * accelerometer hands a minute of readings over at once and wakes the phone itself, but only one whose queue holds that
 * minute (300 readings) is used; others keep the plain accelerometer and the lock, as before.
 */
object BedBatch {
    const val RATE_US = 200_000
    const val LATENCY_US = 60_000_000

    fun fits(fifoMax: Int): Boolean = fifoMax > 0 && fifoMax.toLong() * RATE_US >= LATENCY_US
}

/**
 * 5.1.2 part 2, a cut: rooms at home asked one Wi-Fi scan at every still fix (every 15 minutes while the phone lay still
 * at home). Now a scan is asked only when the phone moved since the last one (20 or more steps on its step counter, or a
 * restart), never under 15 % battery off the charger; the results other apps' scans leave are still read every time.
 */
object RoomsScanPlan {
    const val MOVED_STEPS = 20L
    const val LOW_BATTERY = 15

    fun ask(last: CounterSample?, now: CounterSample?, battery: Int?, charging: Boolean): Boolean {
        if (battery != null && battery < LOW_BATTERY && !charging) return false
        if (now == null || last == null) return true
        if (PhoneCount.restarted(last, now)) return true
        return now.count - last.count >= MOVED_STEPS
    }
}
