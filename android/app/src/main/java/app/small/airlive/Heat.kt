package app.small.airlive

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 5.1.3 HOTFIX (user ask, 15 Dec 2026 ~15:05 UTC: "Phone is heating way too much and the batter drained to zero in 1hr
 * of outdoors"; ~15:20 UTC: "Consumption Should be under 1% in one hour"; 15:21 UTC: "Yes manual recording"). The rules,
 * pure (JVM tests: HeatTest); the phone side is HeatAndroid.kt.
 *  - Location with no Air Live screen open (screen off, or another app on it): a GPS fix every 10 s, handed over 2 minutes
 *    at a time so the phone sleeps in between (Android 11 and older: one by one), and no network location. Stepped down (an
 *    hour over the budget, or the phone warm): every 30 s, still handed over every 2 minutes (the trail's 5-minute and Auto
 *    record's 3-minute stop rules must see each move in time). Only with an Air Live screen
 *    open is GPS once a second (the screen itself draws more than the budget, so that time is shown, not capped).
 *  - The budget: Air Live under 1 % of the battery an hour, measured on the phone (9b's power log: each part's time with the
 *    screen off times its mA measured on this phone, else the typical figure in [PwrTypical], plus Air Live's CPU time).
 *    An hour over it steps Air Live down by itself until an hour is back under [PowerBudget.HOLD_PCT].
 *  - Heat: Android's thermal status (Android 10+). Moderate or above = the lowest location mode, motion off; severe or above
 *    = the day trail and a recording that started by itself stop, and the notification says why.
 *  - Battery: under 20 % off the charger, or battery saver on = Auto record (Record by itself and the day trail's starts)
 *    pauses for the rest of the day.
 */

/** How often GPS runs, by what is on show. */
enum class LocMode(val everyMs: Long, val minM: Float, val batchMs: Long, val key: String) {
    /** An Air Live screen is open: once a second, one by one, network location until GPS has a fix (as before). */
    FULL(1_000L, 0f, 0L, PwrPart.GPS_APP),
    /**
     * No Air Live screen open: every 10 s, handed over 2 minutes at a time (Android 11 and older: one by one); no network
     * location. 5.1.3 review: no distance filter (minM 0): on Android 11 and older one would deliver nothing while still, and
     * with nothing waking the phone a recording that started by itself could not stop.
     */
    LOW(10_000L, 0f, 120_000L, PwrPart.GPS_LOW),
    /**
     * Stepped down (an hour over the budget, or the phone warm): every 30 s, also handed over every 2 minutes (5 minutes at a
     * time would outlast the trail's 5-minute and Auto record's 3-minute stop rules and stop a walk mid-way).
     */
    LOWEST(30_000L, 0f, 120_000L, PwrPart.GPS_LOWEST);

    /** Network location is asked only on screen (it asks for Wi-Fi scans and cell lookups each time). */
    val network: Boolean get() = this == FULL
}

/** What Android's thermal status asks of Air Live. */
enum class HeatStep { OK, LOWER, STOP }

object HeatRule {
    /** Round 6 C-148: the step-down's time at process start: the saved one, else now (written back: true). */
    fun steppedSeed(stepped: Boolean, saved: Long, now: Long): Pair<Long, Boolean> = when {
        !stepped -> 0L to false
        saved > 0 -> saved to false
        else -> now to true
    }

    /** PowerManager.THERMAL_STATUS_MODERATE / _SEVERE (Android 10+; 0 none, 1 light, 4 critical, 5 emergency, 6 shutdown). */
    const val MODERATE = 2
    const val SEVERE = 3

    fun of(status: Int): HeatStep = when {
        status >= SEVERE -> HeatStep.STOP
        status >= MODERATE -> HeatStep.LOWER
        else -> HeatStep.OK
    }

    /** The words Android's status gets on the page and in the notification. */
    fun words(status: Int): String = when {
        status >= 4 -> "very hot"
        status >= SEVERE -> "hot"
        status >= MODERATE -> "warm"
        status >= 1 -> "a little warm"
        else -> "cool"
    }

    /** The notification when heat stopped what was running by itself. */
    fun stopNote(trail: Boolean, record: Boolean): Pair<String, String> {
        val what = when {
            trail && record -> "The day trail and the recording that started by itself"
            record -> "The recording that started by itself"
            else -> "The day trail"
        }
        return "Air Live stopped: the phone is hot" to "$what stopped, because Android says the phone is hot. What was recorded is kept (a walk that started by itself when it lasted 5 minutes or more); it starts again with your next walk once the phone cools."
    }
}

/** Where GPS goes now (pure: the engine, the trail and the tests ask the same question). */
object LowPower {
    /**
     * [appOnScreen] = an Air Live screen is open with the screen on; [test] = a heart test that measures distance by GPS runs
     * (the walk test, the pursuer: minutes long, started by you); [stepped] = an hour went over the budget.
     */
    fun mode(appOnScreen: Boolean, test: Boolean, heat: HeatStep, stepped: Boolean): LocMode = when {
        test && heat != HeatStep.STOP -> LocMode.FULL
        heat != HeatStep.OK || stepped -> LocMode.LOWEST
        appOnScreen -> LocMode.FULL
        else -> LocMode.LOW
    }

    /** The trail's GPS: on screen its own pace (2 to 5 s by the way you move, one by one), else the recording's off-screen plan. */
    fun trail(appOnScreen: Boolean, doing: Doing?, heat: HeatStep, stepped: Boolean): LocMode? =
        if (appOnScreen && heat == HeatStep.OK && !stepped) null else mode(false, false, heat, stepped)

    /** The route a mode draws, in words (points a minute and their spacing at a walk and a run, the usual GPS error). */
    fun resolution(m: LocMode): String = when (m) {
        LocMode.FULL -> "a point every second"
        LocMode.LOW -> "a point every 10 s: about 14 m apart walking, 30 m running, 60 m riding; GPS error usually 5 to 15 m"
        LocMode.LOWEST -> "a point every 30 s: about 40 m apart walking, 90 m running, 180 m riding; GPS error usually 5 to 15 m"
    }

    /**
     * A batched fix's time (the engine passes it from the fix's elapsed-realtime stamp, else its GPS time): its own time, held
     * between the batch's oldest believable age and now, so the route's times keep their order (none: when it came).
     */
    fun fixTime(fix: Long, now: Long, m: LocMode): Long {
        val oldest = max(10_000L, m.batchMs + m.everyMs + 60_000L)
        return if (fix <= 0L) now else fix.coerceIn(now - oldest, now)
    }
}

/** 9b's record service holds the CPU awake for one-second rows; 5.1.3: only while an Air Live screen is open is that needed. */
object CpuRule {
    /**
     * The CPU lock: a screen-off heart test and bed motion without a batching accelerometer keep it (as before); a recording
     * no longer does. Its rows come with each band packet and each batch of fixes, which wake the phone by themselves.
     */
    fun needs(labTest: Boolean, bedUnbatched: Boolean): Boolean = labTest || bedUnbatched

    /** With the CPU asleep between band packets, a row is written when a packet comes and the last row is this old. */
    const val ROW_MS = 1_000L

    fun rowDue(sinceLastRowMs: Long): Boolean = sinceLastRowMs >= ROW_MS - 50
}

/** The battery guard for Auto record. */
object BatteryGuard {
    const val LOW = 20

    /** Why Auto record rests for the rest of today (null = it may start). */
    fun why(pct: Int?, charging: Boolean, saver: Boolean): String? = when {
        saver -> SAVER
        pct != null && pct < LOW && !charging -> LOW_WORDS
        else -> null
    }

    const val SAVER = "battery saver is on"
    const val LOW_WORDS = "the battery fell under 20\u202F%" // a narrow no-break space: "20" and "%" stay on one line
}

/** A part's typical mA when this phone has no measurement of it yet (assumed; the measured figure replaces it). */
object PwrTypical {
    fun ma(part: String): Double = when {
        part == PwrPart.GPS_APP || part == PwrPart.GPS_STRIDE -> 30.0
        part == PwrPart.GPS_TRAIL -> 25.0
        part == PwrPart.GPS_LOW || part == PwrPart.TRAIL_LOW -> 10.0
        part == PwrPart.GPS_LOWEST || part == PwrPart.TRAIL_LOWEST -> 5.0
        part == PwrPart.NETLOC_APP -> 15.0
        part == PwrPart.LOC_NOW -> 5.0
        part == PwrPart.LOC_STILL -> 0.3
        part.startsWith("wake.") -> 15.0
        part == PwrPart.BT_BAND -> 2.0
        part.startsWith("scan.") -> 10.0
        part == PwrPart.SENS_BED || part == PwrPart.SENS_EFFORT -> 1.0
        part.startsWith("sensor.") -> 0.5
        else -> 0.0
    }

    /** A counted thing's mAh each (a Wi-Fi scan asked). */
    fun eachMah(part: String): Double = if (part == PwrPart.WIFI_ROOMS || part == PwrPart.WIFI_ROOMS_BG) 0.03 else 0.0

    /** Air Live's own CPU time: mA while it runs (assumed: a mid core at moderate load). */
    const val CPU_MA = 120.0
}

/** One hour of Air Live with the screen off against the budget. */
data class PwrHour(
    val from: Long,
    val to: Long,
    val mah: Double,
    val pct: Double,
    /** The part that drew most, and its mAh (null = nothing on). */
    val top: String?,
    val topMah: Double,
    /** Air Live's own CPU time in the hour (screen off), ms. */
    val cpuMs: Long,
    /** Time with the screen on in the hour (shown, not capped). */
    val screenMs: Long,
    /** Part of the sum is the typical figure (no measurement yet). */
    val typical: Boolean,
) {
    val over: Boolean get() = pct > PowerBudget.PCT_H
}

object PowerBudget {
    /** User ask, 15 Dec: "Consumption Should be under 1% in one hour". */
    const val PCT_H = 1.0
    /** Stepped down stays until an hour comes back under this. */
    const val HOLD_PCT = 0.7
    /** A phone that gives no charge counter: a typical battery. */
    const val FALLBACK_MAH = 5_000
    const val HOUR_MS = 3_600_000L

    /** The battery's full capacity from the charge counter (µAh) at a level (%); null = not given. */
    fun capacity(uah: Long?, pct: Int?): Int? {
        if (uah == null || uah <= 0 || pct == null || pct < 10) return null
        return (uah / 1000.0 / (pct / 100.0)).roundToInt().takeIf { it in 1_000..20_000 }
    }

    /** The newest capacity the log's readings give. */
    fun capacity(events: List<PwrEvent>): Int? =
        events.asReversed().firstNotNullOfOrNull { e -> e.r?.let { r -> capacity(r.uah, r.pct) } }

    fun budgetMah(cap: Int?): Double = (cap ?: FALLBACK_MAH) * PCT_H / 100.0

    /** [from]..[to] (an hour, or less at the end): Air Live's draw with the screen off. */
    fun span(events: List<PwrEvent>, from: Long, to: Long, cap: Int?, steps: Map<String, List<Double>>? = null): PwrHour {
        val ev = events.sortedBy { it.t }
        val st = steps ?: PowerMath.steps(ev, PowerMath.scale(ev.mapNotNull { it.r }))
        val scr = PowerMath.screen(ev)
        val sp = PowerMath.spans(ev, to)
        val per = HashMap<String, Double>()
        var typical = false
        for ((k, l) in sp) {
            if (PwrPart.group(k) == PwrGroup.SERVICES) continue
            var off = 0L
            for (r in l) {
                val a = max(r.first, from); val b = min(r.last, to)
                if (b <= a) continue
                off += (b - a) - PowerMath.screenOnMs(scr, a, b)
            }
            if (off <= 0) continue
            val measured = st[k]?.takeIf { it.isNotEmpty() && PwrPart.group(k) != PwrGroup.WAKE }?.let { PowerMath.median(it) }
            val ma = measured?.coerceAtLeast(0.0) ?: PwrTypical.ma(k).also { if (it > 0) typical = true }
            if (ma > 0) per[k] = (per[k] ?: 0.0) + ma * off / HOUR_MS
        }
        for (e in ev) if (e.ev == PwrEv.COUNT && e.t in from..to) {
            val each = PwrTypical.eachMah(e.part)
            if (each > 0) { per[e.part] = (per[e.part] ?: 0.0) + each * e.n; typical = true }
        }
        // Air Live's own CPU time: the deltas between CPU lines of one process, the part of each gap inside the span, screen off
        var cpu = 0.0
        val lines = ev.filter { it.ev == PwrEv.CPU || it.ev == PwrEv.PROC || it.ev == PwrEv.BOOT }
        for ((a, b) in lines.zipWithNext()) {
            if (a.ev != PwrEv.CPU || b.ev != PwrEv.CPU || b.t <= from || a.t >= to) continue
            val d = b.n - a.n
            val dt = (b.t - a.t).coerceAtLeast(1)
            if (d <= 0) continue
            val x = max(a.t, from); val y = min(b.t, to)
            if (y <= x) continue
            val inSpan = (y - x).toDouble() / dt
            val offFrac = 1.0 - PowerMath.screenOnMs(scr, x, y).toDouble() / (y - x)
            cpu += d * inSpan * offFrac
        }
        if (cpu > 0) per[CPU] = PwrTypical.CPU_MA * cpu / HOUR_MS
        val total = per.values.sum()
        val top = per.maxByOrNull { it.value }
        val pct = total / budgetMah(cap) * PCT_H
        return PwrHour(from, to, total, pct, top?.key, top?.value ?: 0.0, cpu.roundToInt().toLong(), PowerMath.screenOnMs(scr, from, to), typical)
    }

    /**
     * The clock hours from the first one that starts at or after [from] to [to] (the page's 24 bars), oldest first; the
     * last one may be partial. A day back from a time inside an hour is 23 whole hours and the one now: the scrap of an
     * hour 24 hours ago is left out, so the page counts "of 24", not "of 25".
     */
    fun hours(events: List<PwrEvent>, from: Long, to: Long, cap: Int?, zone: ZoneId = ZoneOffset.UTC): List<PwrHour> {
        val ev = events.sortedBy { it.t }
        val st = PowerMath.steps(ev, PowerMath.scale(ev.mapNotNull { it.r }))
        val out = ArrayList<PwrHour>()
        // 5.1.3 review: the phone's clock hours (India is UTC+5:30: hours on UTC would run hh:30 to hh:30)
        val shift = zone.rules.getOffset(Instant.ofEpochMilli(from)).totalSeconds * 1_000L
        val off = Math.floorMod(from + shift, HOUR_MS)
        var h = if (off == 0L) from else from - off + HOUR_MS
        while (h < to) {
            out += span(ev, max(h, from), min(h + HOUR_MS, to), cap, st)
            h += HOUR_MS
        }
        return out
    }

    /**
     * Stepped down after the last hour ([last]: the hour ending now)? An hour over the budget steps down; it stays down
     * until an hour comes back under [HOLD_PCT], so it does not flip back and forth each hour.
     */
    fun stepped(wasStepped: Boolean, last: PwrHour?): Boolean {
        last ?: return wasStepped
        // an hour scaled to a full one: a short log (Air Live just started) is not judged
        if (last.to - last.from < HOUR_MS / 2) return wasStepped
        return last.pct > PCT_H || (wasStepped && last.pct > HOLD_PCT)
    }

    /**
     * 6.0 C-95: the second step. Already stepped down and still over [PCT_H] since: slowing GPS was not enough (the band
     * link, scans, a hold ...), so auto record rests for the day and what started by itself stops. Round 5 C-104: [since]
     * is the span from the step-down to now (at most the last hour), judged once it is 30 minutes long, so the hour that
     * caused the step-down never brings the second step 10 minutes later.
     */
    fun restDay(wasStepped: Boolean, since: PwrHour?): Boolean =
        wasStepped && since != null && since.to - since.from >= HOUR_MS / 2 && since.pct * HOUR_MS / (since.to - since.from) > PCT_H

    /** 6.0 C-95: the reason the AUTO RECORD block shows for the day's rest. */
    const val REST_WHY = "an hour went over 1 % of the battery after the step-down"

    /** The CPU's name in [PwrHour.top]. */
    const val CPU = "cpu"

    fun label(part: String?): String = when (part) {
        null -> "nothing"
        CPU -> "Air Live's own CPU time"
        else -> PwrPart.label(part)
    }

    /** The page's line for an hour. */
    fun line(h: PwrHour): String = "${Fmt.num(h.pct, 1)} % · ${PwrWords.mah(h.mah)}" +
        (if (h.top != null && h.mah > 0) " · most: ${label(h.top)}" else "")
}

/** What the Battery use page and the AUTO RECORD block show of the guards (HeatPart). */
data class HeatUi(val status: Int = 0, val stepped: Boolean = false, val last: PwrHour? = null)

/** The page's "Now" line: what the guards do at this moment. */
object GuardWords {
    fun now(h: HeatUi, ar: AutoRecUi): String = listOfNotNull(
        when (HeatRule.of(h.status)) {
            HeatStep.STOP -> "Phone hot: the trail and recordings that started by themselves stopped, GPS at its lowest"
            HeatStep.LOWER -> "Phone warm: GPS at its lowest (a fix every 30 s, handed over every 2 minutes), motion off"
            HeatStep.OK -> null
        },
        if (h.stepped) "Stepped down: an hour went over 1 %, so GPS takes a fix every 30 s until an hour is back under 0.7 %" else null,
        ar.rest?.let { "Auto record paused for today: $it" },
    ).ifEmpty { listOf("Within the budget: with no Air Live screen open, GPS takes a fix every 10 s, handed over every 2 minutes") }
        .joinToString(". ")
}
