package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.5, fork E (the evening and the band): P1 tonight's sleep opportunity, P2 alarm against natural wake, P12 out
 * of bed after, P17 tonight's data check, W8 sync nudge, Y5 share-heart-rate guard. This file is the pure part: every
 * rule and number here is tested off the phone (EveTest). The Android side is EveAndroid.kt ([EveBand]); the cards,
 * sections and the Tonight screen are ClearEve.kt.
 *
 * Every heart value is the band's. The lights-out time, the out-of-bed minutes and the morning kinds are worked out on
 * this phone from the band's nights and steps and the phone's own alarm times, and each says how on screen.
 */

/** P2: one read of the phone's next alarm: when it was read and when the alarm is due (epoch ms). */
data class AlarmRead(val readAt: Long, val alarmAt: Long) {
    fun line() = "$readAt,$alarmAt"

    companion object {
        fun parse(l: String): AlarmRead? {
            val p = l.trim().split(',')
            if (p.size < 2) return null
            val r = p[0].toLongOrNull() ?: return null
            val a = p[1].toLongOrNull() ?: return null
            return AlarmRead(r, a)
        }
    }
}

/** Fork E's live state ([OutUi.eve]). Nothing shows until [ready] (the part has read its files). */
data class EveUi(
    val ready: Boolean = false,
    /** P1 / P2: the phone's next alarm as last read (null = none set) and when it was read. */
    val nextAlarm: Long? = null,
    val alarmReadAt: Long = 0L,
    /** P2: the alarm times kept, oldest first (120 days). */
    val alarms: List<AlarmRead> = emptyList(),
    /** P2: the band's stage at the alarm minute, kept per morning (the day the night ended) while that night was the newest. */
    val stages: Map<LocalDate, String> = emptyMap(),
    /** P12: per morning, the minutes from the band's final wake to its first 20 steps (missing = no minutes or not reached). */
    val outOfBed: Map<LocalDate, Int> = emptyMap(),
    /** Y5: when the band link now began (epoch ms; null = not linked) and the heart rate packets counted before it. */
    val linkSince: Long? = null,
    val pktsAtLink: Int = 0,
    /** P17 / W8: the band's battery as last read and when (epoch ms). */
    val battery: Int? = null,
    val batteryAt: Long = 0L,
    /** W8 / Y5: what happened when "Open Google Health" could not open it (null = it opened, or not tried). */
    val openNote: String? = null,
)

sealed interface EveCmd {
    data object Refresh : EveCmd
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : EveCmd
    /** W8 / Y5: open the band's app (Google Health) so it syncs, or so Share heart rate can be switched on. */
    data object OpenBandApp : EveCmd
}

object EveText {
    /** One privacy paragraph (empty = nothing to add). */
    const val PRIVACY = "Mornings and evenings (4.5): tonight's sleep opportunity and alarm against natural wake read the " +
        "time of the phone's next alarm (Android gives it to any app; no permission) and keep those alarm times for 120 days, " +
        "with the band's sleep stage at the alarm minute, in private storage on this phone. The data check, sync ages and the " +
        "Share heart rate check read only what the app already has (the band's battery, its link, Health Connect's newest " +
        "record). Nothing of it leaves the phone."
}

/** The switches and small settings ("outside" prefs). */
object EveKeys {
    const val P1_NOTE = "p1.note"
    const val P17_NOTE = "p17.note"
    /** The band's battery as last read: "pct,epochMs". */
    const val BATT = "w8.batt"
    /** What the closed-app evening alarm (and, round 7 C-159, the morning brief's arming) needs, kept each tick the app runs:
     *  "need,fall,a19(0/1),fallN,usualWakeMin,nights,extra,owed" (empty parts = unknown); read back by [Eve.keptPlan]. */
    const val PLAN = "p1.plan"
    /** The lights-out (epoch ms) the evening notification was last sent for. */
    const val SENT = "p1.sent"
}

private const val MIN_MS = 60_000L
private const val HOUR_MS = 3_600_000L

// ---------------------------------------------------------------- P1 tonight's sleep opportunity

/** The usual time to fall asleep: the A19 timer's median ([a19]) or, without 3 timer results, the usual minutes awake in bed. */
data class Fall(val min: Int, val a19: Boolean, val n: Int)

/** P1: when to sleep for the next wake ([wakeAt], the alarm or, without one, the usual wake time). */
/** Round 5 C-114: [extra] = the minutes of sleep debt added to tonight (up to an hour, as the brief and the bed nudge). */
data class Opportunity(val wakeAt: Long, val fromAlarm: Boolean, val need: Int, val fall: Fall?, val lightsOut: Long, val usualNights: Int, val extra: Int = 0, val owed: Int = 0)

object Eve {
    const val A19_KEY = "lab.asleep"
    const val NIGHTS = 14
    /** P2: the band's final wake from this many minutes before the alarm to [ALARM_AFTER] after it = the alarm ended the sleep. */
    const val ALARM_BEFORE = 5
    const val ALARM_AFTER = 15
    /** P2: a night's alarm is one due from the night's start to this long after its end. */
    const val ALARM_WINDOW_MS = 3 * HOUR_MS
    const val KEEP_ALARMS_MS = 120L * 24 * HOUR_MS
    /** P12: the steps since waking that count as up. */
    const val UP_STEPS = 20
    /** P17 */
    const val LOW_BATTERY = 20
    const val BATTERY_FRESH_MS = 12 * HOUR_MS
    /** "Last sync recent": the same 2 h as W8's nudge, so the check and the sync line never disagree. */
    const val SYNC_OK_MS = 2 * HOUR_MS
    const val WRIST_MS = 10 * MIN_MS
    /** W8: "over 2 hours old". */
    const val STALE_MS = SYNC_OK_MS
    const val CHIP_LOW = 15
    /** Y5 */
    const val LINK_WAIT_S = 30
    const val STOPPED_S = 60

    private fun median(v: List<Double>): Double? {
        val s = v.sorted()
        if (s.isEmpty()) return null
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun medianInt(v: List<Int>): Int? = median(v.map { it.toDouble() })?.roundToInt()

    /** The usual time to fall asleep: the median of the last 14 A19 results with 3 or more, else the median minutes awake
     *  in bed (in bed minus asleep, 0 to 120) of the last 14 nights with 3 or more; null under that. */
    fun fallAsleep(results: List<LabResult>, nights: List<Sleep>): Fall? {
        val a = results.filter { it.key == A19_KEY && it.value >= 0 }.sortedBy { it.t }.takeLast(NIGHTS)
        if (a.size >= 3) return Fall(median(a.map { it.value })!!.roundToInt(), true, a.size)
        val ns = nights.sortedBy { it.end }.takeLast(NIGHTS)
        if (ns.size < Brief.MIN_NIGHTS) return null
        return Fall(medianInt(ns.map { (it.inBed - it.asleep).coerceIn(0, 120) })!!, false, ns.size)
    }

    /**
     * P1: lights out = the wake time - the sleep need - the usual time to fall asleep. The wake time is the phone's next
     * alarm when one is due, else the usual wake time ([usualWakeMin], minutes after midnight) next coming; null = neither.
     */
    fun opportunity(
        nextAlarm: Long?, need: Int, fall: Fall?, usualWakeMin: Int?, usualNights: Int, now: Long, zone: ZoneId, extra: Int = 0, owed: Int = 0,
        upAt: Long? = null,
    ): Opportunity? {
        // round 5 C-113: only an alarm due within 20 h is tonight's (a Monday alarm on a Friday evening is not)
        // round 6 C-149: nor one due sooner than the sleep need away from the usual wake (a nap, a daytime alarm);
        // round 7 C-149: the usual wake next coming, so after the user is up a sooner alarm is never tonight's wake
        // round 8 C-149: up from last night ([upAt]) before the alarm or the usual wake: tomorrow's wake, never "6 h 55 m ago"
        val alarm = Brief.tonightAlarm(nextAlarm, need, usualWakeMin, now, zone, upAt)
        val wake = alarm ?: usualWakeMin?.let { Brief.nextWake(now, it, zone, upAt, need) } ?: return null
        // round 5 C-114: the brief's plan: need + up to an hour of the debt + the usual time to fall asleep
        val lo = wake - (need + extra + (fall?.min ?: 0)) * MIN_MS
        return Opportunity(wake, alarm != null, need, fall, lo, usualNights, extra, owed)
    }

    /** P1: the card shows in the evening: from 18:00 before lights out (or 4 h before it if earlier) to 2 h after it, and
     *  only while the wake time is at most 20 h away. */
    fun eveningShows(o: Opportunity, now: Long, zone: ZoneId): Boolean {
        if (o.wakeAt - now > 20 * HOUR_MS || o.wakeAt <= now) return false
        val lo = Instant.ofEpochMilli(o.lightsOut).atZone(zone)
        val day = if (lo.hour >= 18) lo.toLocalDate() else lo.toLocalDate().minusDays(1)
        val six = day.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        return now >= min(six, o.lightsOut - 4 * HOUR_MS) && now <= o.lightsOut + 2 * HOUR_MS
    }

    /** P1's sentence: "Alarm 06:30. For 7 h 30 m of sleep plus your usual 14 min to fall asleep: lights out by 22:46, in 52 min." */
    fun sentence(o: Opportunity, now: Long, zone: ZoneId): String {
        val head = if (o.fromAlarm) "Alarm ${clock(o.wakeAt, zone)}." else "No alarm for tonight; your usual wake time is ${clock(o.wakeAt, zone)}."
        val debt = if (o.extra > 0) " plus ${Fmt.dur(o.extra)} of your ${Fmt.dur(o.owed)} sleep debt" else ""
        val fall = debt + (o.fall?.let { f -> if (f.a19) " plus your usual ${Fmt.dur(f.min)} to fall asleep" else " plus your usual ${Fmt.dur(f.min)} awake in bed" } ?: "")
        val gap = ((o.lightsOut - now) / MIN_MS).toInt()
        val whenWords = if (gap >= 0) "in ${Fmt.dur(gap)}" else "${Fmt.dur(-gap)} ago"
        return "$head For ${Fmt.dur(o.need)} of sleep$fall: lights out by ${clock(o.lightsOut, zone)}, $whenWords."
    }

    /**
     * P1's card line: "Alarm 06:30 · 7 h 30 m of sleep + 14 min to fall asleep · in 52 min". Round 6 P-93: every part that
     * moved lights out is on the line (the hour of debt too), so wake − the parts = lights out on the card itself.
     */
    fun cardLine(o: Opportunity, now: Long, zone: ZoneId): String {
        val gap = ((o.lightsOut - now) / MIN_MS).toInt()
        return listOfNotNull(
            if (o.fromAlarm) "Alarm ${clock(o.wakeAt, zone)}" else "No alarm set · usual wake ${clock(o.wakeAt, zone)}",
            "${Fmt.dur(o.need)} of sleep" + (if (o.extra > 0) " + ${Fmt.dur(o.extra)} of your ${Fmt.dur(o.owed)} sleep debt" else "") +
                (o.fall?.let { f -> " + ${Fmt.dur(f.min)} " + if (f.a19) "to fall asleep" else "awake in bed" } ?: ""),
            if (gap >= 0) "in ${Fmt.dur(gap)}" else "${Fmt.dur(-gap)} ago",
        ).joinToString(" · ")
    }

    /**
     * P1's method line (the (i) and the screen). Round 7 P-113: every part that moved lights out is named, the hour of debt
     * too, so the wake minus the parts is the lights out above it (05:15 − 8 h − 1 h − 26 min = 19:49).
     */
    fun how(o: Opportunity, zone: ZoneId): String {
        val wake = if (o.fromAlarm) "the phone's next alarm (${clock(o.wakeAt, zone)})" else "your usual wake time over ${o.usualNights} nights (${clock(o.wakeAt, zone)}), since no alarm is set"
        val debt = if (o.extra > 0) ", minus ${Fmt.dur(o.extra)} of your ${Fmt.dur(o.owed)} sleep debt" else ""
        val fall = when {
            o.fall == null -> ". Your usual time to fall asleep needs 3 nights or 3 fall-asleep timer results, so none is added."
            o.fall.a19 -> ", minus your usual time to fall asleep: the middle of your last ${o.fall.n} fall-asleep timer results (${Fmt.dur(o.fall.min)})."
            else -> ", minus your usual minutes awake in bed over ${o.fall.n} nights (${Fmt.dur(o.fall.min)}); the fall-asleep timer under Heart tests measures the real time to fall asleep."
        }
        return "Worked out on this phone: $wake, minus your sleep need (${Fmt.dur(o.need)})" + debt + fall
    }

    /** "06:30" in [zone]. */
    fun clock(ms: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())

    /** "14:05" today, "Mon 7 Dec 14:05" on another day. */
    fun stamp(ms: Long, now: Long, zone: ZoneId): String {
        val d = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return if (d == today) clock(ms, zone) else "${Fmt.date(d, today)} ${clock(ms, zone)}"
    }

    /** "just now", "45 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long, now: Long): String {
        val m = ((now - ms) / MIN_MS).toInt()
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 48 * 60 -> "${(m / 60.0).roundToInt()} h ago"
            else -> "${m / 1440} days ago"
        }
    }

    // ---------------------------------------------------------------- P2 alarm against natural wake

    /** The alarm reads kept: a new read only when the alarm changed (or none was kept yet), older than 120 days dropped. */
    fun keep(alarms: List<AlarmRead>, next: Long?, now: Long): List<AlarmRead> {
        val kept = alarms.filter { now - it.readAt <= KEEP_ALARMS_MS }
        // no alarm set is kept as alarmAt 0, so a cancelled alarm is seen as not ringing
        val v = next ?: 0L
        return if (kept.lastOrNull()?.alarmAt == v) kept else kept + AlarmRead(now, v)
    }

    /** True when the alarm due at [a] rang: the newest read before it still had it as the next alarm. */
    fun rang(alarms: List<AlarmRead>, a: Long): Boolean = a > 0 && alarms.filter { it.readAt < a }.maxByOrNull { it.readAt }?.alarmAt == a

    /** The night's alarm: the first alarm that rang from the night's start to 3 h after its end. */
    fun nightAlarm(n: Sleep, alarms: List<AlarmRead>): Long? {
        val from = n.start.toEpochMilli()
        val to = n.end.toEpochMilli() + ALARM_WINDOW_MS
        return alarms.map { it.alarmAt }.distinct().filter { it in from..to && rang(alarms, it) }.minOrNull()
    }

    /** How the night ended; null when the alarm times were not kept yet that night (the log began after its start). */
    fun kind(n: Sleep, alarms: List<AlarmRead>): WakeKind? {
        val first = alarms.minOfOrNull { it.readAt } ?: return null
        if (first > n.start.toEpochMilli()) return null
        val a = nightAlarm(n, alarms) ?: return WakeKind.NONE
        val d = (n.end.toEpochMilli() - a) / MIN_MS.toDouble()
        return when {
            d < -ALARM_BEFORE -> WakeKind.BEFORE
            d <= ALARM_AFTER -> WakeKind.ALARM
            else -> WakeKind.AFTER
        }
    }

    /** The band's stage at [t] from a night's stage rows (DEEP, LIGHT, REM, AWAKE); null outside them. */
    fun stageAt(rows: List<HcRow>, t: Long): String? = rows.firstOrNull { r ->
        r.kind in setOf(Kind.DEEP, Kind.LIGHT, Kind.REM, Kind.AWAKE) && t >= r.start.toEpochMilli() && t < r.end.toEpochMilli()
    }?.kind?.let { when (it) { Kind.DEEP -> "deep"; Kind.LIGHT -> "light"; Kind.REM -> "REM"; else -> "awake" } }

    /** 5.2 B2 (P2 for older mornings): the band's stage at [alarmAt] from a night's stage runs (0 awake, 1 REM, 2 light,
     *  3 deep); "awake" when the alarm rang at or after the night's end ([endMs]); null when the night has no stages or the
     *  minute falls between runs. */
    fun stageAtRuns(runs: List<StageRun>, alarmAt: Long, endMs: Long): String? {
        if (runs.none { it.stage != 0 }) return null
        if (alarmAt >= endMs) return "awake"
        val r = runs.firstOrNull { alarmAt >= it.fromMs && alarmAt < it.toMs } ?: return null
        return when (r.stage) { 3 -> "deep"; 2 -> "light"; 1 -> "REM"; else -> "awake" }
    }

    /**
     * 5.2 B2 (P2): [stages] with the stage at the alarm minute added for every night in [nights] (the Sleep cycles part's
     * nights of the last 60 days with their stage runs, from Health Connect's sleep sessions, else the stages the heart graph
     * kept) whose alarm rang and that has no stage kept yet. A kept stage is never replaced. The newest [keep] dates are kept.
     */
    fun fillStages(stages: Map<LocalDate, String>, nights: List<NightRead>, alarms: List<AlarmRead>, keep: Int = 200): Map<LocalDate, String> {
        val add = HashMap<LocalDate, String>()
        for (n in nights) {
            if (stages.containsKey(n.date) || add.containsKey(n.date) || !n.staged) continue
            val a = nightAlarm(Sleep(Instant.ofEpochMilli(n.startMs), Instant.ofEpochMilli(n.endMs), 0), alarms) ?: continue
            stageAtRuns(n.runs, a, n.endMs)?.let { add[n.date] = it }
        }
        if (add.isEmpty()) return stages
        return (stages + add).toList().sortedBy { it.first }.takeLast(keep).toMap()
    }

    /**
     * Every kept night (main sleeps by the day they ended, newest first) with its alarm, how it ended, the stage the alarm
     * rang into (kept mornings only), its REM minutes, minutes to out of bed (P12) and the first phone use.
     */
    fun mornings(days: List<DayRec>, today: LocalDate, alarms: List<AlarmRead>, stages: Map<LocalDate, String>, outOfBed: Map<LocalDate, Int>, firstUse: Map<LocalDate, Long>): List<Morning> =
        days.filter { it.night != null && !it.date.isAfter(today) }.sortedByDescending { it.date }.map { d ->
            val n = d.night!!
            Morning(d.date, n.end, nightAlarm(n, alarms), kind(n, alarms), stages[d.date], n.rem, outOfBed[d.date], firstUse[d.date])
        }

    /** P2: REM on alarm mornings against the mornings you woke before the alarm or had none: averages, from 3 of each. */
    fun remCompare(ms: List<Morning>, min: Int = 3): RemCompare? {
        val al = ms.filter { it.kind == WakeKind.ALARM }.mapNotNull { it.rem }
        val nat = ms.filter { it.kind == WakeKind.BEFORE || it.kind == WakeKind.NONE }.mapNotNull { it.rem }
        if (al.size < min || nat.size < min) return null
        return RemCompare(al.average(), al.size, nat.average(), nat.size)
    }

    /** A morning in words: "Woke 06:21, 9 min before the alarm (06:30)". */
    fun morningLine(m: Morning, zone: ZoneId): String {
        val wake = clock(m.wake.toEpochMilli(), zone)
        val a = m.alarmAt?.let { clock(it, zone) }
        val gap = m.alarmAt?.let { ((m.wake.toEpochMilli() - it) / MIN_MS).toInt() }
        return when (m.kind) {
            WakeKind.ALARM -> "The alarm at $a ended your sleep" + (m.stage?.let { if (it == "awake") " (you were awake)" else ", in $it sleep" } ?: "")
            WakeKind.BEFORE -> "Woke $wake, ${Fmt.dur(-(gap ?: 0))} before the alarm ($a)"
            WakeKind.AFTER -> "Woke $wake, ${Fmt.dur(gap ?: 0)} after the alarm ($a)"
            WakeKind.NONE -> "Woke $wake with no alarm set"
            null -> "Woke $wake"
        }
    }

    // ---------------------------------------------------------------- P12 out of bed after

    /** Minutes from the band's final wake to the minute its steps since waking reach [need] (the wake minute counts);
     *  [steps] per minute from [dayStart]; null when not reached within [maxMin] or out of range. */
    fun outOfBed(wake: Instant, dayStart: Instant, steps: IntArray, need: Int = UP_STEPS, maxMin: Int = 240): Int? {
        val w = ((wake.toEpochMilli() - dayStart.toEpochMilli()) / MIN_MS).toInt()
        if (w < 0 || w >= steps.size) return null
        var sum = 0
        for (m in w until min(steps.size, w + maxMin)) {
            sum += max(0, steps[m])
            if (sum >= need) return m - w
        }
        return null
    }

    /** P12's line: "Out of bed 12 min after waking · alarm 06:30 · first phone use 06:24". */
    fun upLine(m: Morning, zone: ZoneId, usage: Boolean): String? {
        val up = m.outOfBed ?: return null
        return listOfNotNull(
            if (up == 0) "Up within a minute of waking" else "Out of bed ${Fmt.dur(up)} after waking",
            m.alarmAt?.let { "alarm ${clock(it, zone)}" },
            m.firstUse?.let { "first phone use ${clock(it, zone)}" } ?: if (!usage) "first phone use needs usage access" else null,
        ).joinToString(" · ")
    }

    // ---------------------------------------------------------------- P17 tonight's data check

    /**
     * P17: from 2 h before lights out ([bedAt] = P1's lights out, else the bed plan's bedtime; null = 23:00) to 03:00.
     * Round 7 C-159: or to 1 h after lights out when that is later, so a late plan keeps the card through the hour before
     * bed: lights out 05:10 (a 13:30 wake) shows it 03:10 to 06:10, 04:10 (with debt) 02:10 to 05:10; a 22:46 lights out
     * still shows it 20:46 to 03:00.
     */
    fun checkShows(bedAt: Long?, now: Long, zone: ZoneId): Boolean {
        val z = Instant.ofEpochMilli(now).atZone(zone)
        val night = if (z.hour < 12) z.toLocalDate().minusDays(1) else z.toLocalDate()
        val three = night.plusDays(1).atTime(3, 0).atZone(zone).toInstant().toEpochMilli()
        val nightStart = night.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val bed = bedAt?.takeIf { it in nightStart..three + 6 * HOUR_MS } ?: night.atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        return now >= bed - 2 * HOUR_MS && now <= max(three, bed + HOUR_MS)
    }

    /**
     * Round 7 C-159: tonight's bedtime plan from the values kept for the closed-app path ([EveKeys.PLAN]), the same
     * [BedPlan] Brief.bedPlan gives while the app runs (bed = usual wake - need - debt hour - time to fall asleep); null
     * without a usual wake (under 3 nights) or with nothing kept.
     */
    fun keptPlan(v: String?): BedPlan? {
        val p = v?.split(',') ?: return null
        val need = p.getOrNull(0)?.toIntOrNull() ?: return null
        val wake = p.getOrNull(4)?.toIntOrNull() ?: return null
        val awake = p.getOrNull(1)?.toIntOrNull() ?: 0
        val extra = p.getOrNull(6)?.toIntOrNull() ?: 0
        return BedPlan(Math.floorMod(wake - need - extra - awake, 1440), wake, need, extra, awake, p.getOrNull(5)?.toIntOrNull() ?: 0,
            p.getOrNull(7)?.toIntOrNull() ?: 0, a19 = p.getOrNull(2) == "1")
    }

    /**
     * Round 7 C-171: tonight's one plan from the kept values ([EveKeys.PLAN]) and the phone's next [alarm], as
     * [Brief.tonight] gives it while the app runs: the usual plan with the alarm when it is tonight's wake, else under
     * 3 nights the alarm's alone ([Brief.alarmOnly]: the kept need, and the kept time to fall asleep when it is the
     * timer's). Null with nothing kept, or under 3 nights with no alarm that is tonight's wake.
     */
    fun keptTonight(v: String?, alarm: Long?, now: Long, zone: ZoneId): BedPlan? {
        Brief.withAlarm(keptPlan(v), alarm, now, zone)?.let { return it }
        val p = v?.split(',') ?: return null
        val need = p.getOrNull(0)?.toIntOrNull() ?: return null
        val fall = p.getOrNull(1)?.toIntOrNull()?.let { Fall(it, p.getOrNull(2) == "1", p.getOrNull(3)?.toIntOrNull() ?: 0) }
        return Brief.alarmOnly(alarm, need, fall, p.getOrNull(5)?.toIntOrNull() ?: 0, now, zone)
    }

    /**
     * Round 7 C-159: a change of the phone's next alarm ([was] -> [next]) re-plans the morning brief and the bed nudge,
     * except when [was] is the alarm ringing now (due by a minute from [now]): then the brief stays where that alarm put it
     * (a 12:30 alarm ringing never sends the 13:00 brief back to 14:00).
     */
    fun alarmMoved(was: Long?, next: Long?, now: Long): Boolean = was != next && (was == null || was > now + MIN_MS)

    fun check(i: CheckIn): DataCheck {
        val z = i.zone
        val battery = when {
            i.battery != null && i.now - i.batteryAt <= BATTERY_FRESH_MS ->
                if (i.battery >= LOW_BATTERY) CheckLine(CheckItem.BATTERY, CheckState.OK, "${Fmt.pct(i.battery)}, read ${stamp(i.batteryAt, i.now, z)}")
                else CheckLine(CheckItem.BATTERY, CheckState.FIX, "${Fmt.pct(i.battery)}, read ${stamp(i.batteryAt, i.now, z)}: charge it", "Battery ${Fmt.pct(i.battery)}: charge the band before bed")
            i.battery != null -> CheckLine(CheckItem.BATTERY, CheckState.UNKNOWN, "Not read since ${stamp(i.batteryAt, i.now, z)} (${Fmt.pct(i.battery)} then)")
            else -> CheckLine(CheckItem.BATTERY, CheckState.UNKNOWN, "Not read yet: it shows once the band links to Air Live")
        }
        val sync = when {
            i.newest == null -> CheckLine(CheckItem.SYNC, CheckState.UNKNOWN, if (i.hcRead) "No band record in Health Connect yet" else "Health Connect not read")
            i.now - i.newest <= SYNC_OK_MS -> CheckLine(CheckItem.SYNC, CheckState.OK, "${stamp(i.newest, i.now, z)}, ${ago(i.newest, i.now)}")
            else -> CheckLine(CheckItem.SYNC, CheckState.FIX, "${stamp(i.newest, i.now, z)}, ${ago(i.newest, i.now)}", "Last sync ${ago(i.newest, i.now)}: open Google Health so the band syncs")
        }
        val wrist = when {
            i.connected && i.contact == false -> CheckLine(CheckItem.WRIST, CheckState.FIX, "Not touching your skin", "The band is not touching your skin: wear it snug")
            i.connected && i.liveBeat -> CheckLine(CheckItem.WRIST, CheckState.OK, "Heart rate live now")
            i.hrNewest != null && i.now - i.hrNewest <= WRIST_MS -> CheckLine(CheckItem.WRIST, CheckState.OK, "Heart reading ${stamp(i.hrNewest, i.now, z)}")
            else -> CheckLine(CheckItem.WRIST, CheckState.UNKNOWN, "Not linked now" + (i.hrNewest?.let { "; last heart reading ${stamp(it, i.now, z)}" } ?: ""))
        }
        val share = when {
            i.share != null -> CheckLine(CheckItem.SHARING, CheckState.FIX, "Looks off: no heart rate from the band", "Share heart rate looks off: ${SHARE_TAPS}")
            i.connected && i.liveBeat -> CheckLine(CheckItem.SHARING, CheckState.OK, "On")
            else -> CheckLine(CheckItem.SHARING, CheckState.UNKNOWN, "Not linked now")
        }
        return DataCheck(listOf(battery, sync, wrist, share))
    }

    // ---------------------------------------------------------------- Y5 share-heart-rate guard

    const val SHARE_TAPS = "open Google Health > Fitbit Air > Share heart rate, and switch it on"

    /**
     * Y5: the band is near but sends no heart rate: linked 30 s with no packet, no packet for 60 s while linked, linked
     * without the Heart Rate service, or seen in a scan without it. Never for a plain "not linked".
     */
    fun shareOff(connected: Boolean, linkSince: Long?, now: Long, packetsSinceLink: Int, hrStaleS: Int, services: List<UUID>, found: List<Found>, device: String?): ShareOff? {
        if (connected) {
            if (services.isNotEmpty() && HeartRate.SERVICE !in services) return ShareOff(ShareWhy.NO_SERVICE, 0)
            val linkedS = linkSince?.let { ((now - it) / 1000).toInt() } ?: return null
            if (linkedS < LINK_WAIT_S) return null
            if (packetsSinceLink <= 0) return ShareOff(ShareWhy.NEVER, linkedS)
            if (hrStaleS >= STOPPED_S) return ShareOff(ShareWhy.STOPPED, hrStaleS)
            return null
        }
        val seen = found.firstOrNull { f -> f.rssi != 0 && !f.heartRate && (f.name.contains("fitbit", ignoreCase = true) || (device != null && f.name == device)) }
        return seen?.let { ShareOff(ShareWhy.ADVERT, 0) }
    }

    /** Y5 from the app's state now (null = nothing to say, or before the part has read its state). */
    fun shareOf(s: UiState, now: Long): ShareOff? {
        val e = s.out.eve
        if (!e.ready) return null
        return shareOff(s.connected, e.linkSince, now, s.hrPackets - e.pktsAtLink, s.hrStaleS, s.band.map { it.uuid }, s.found, s.device)
    }

    fun shareWords(o: ShareOff): String = when (o.why) {
        ShareWhy.NEVER -> "Linked to your band for ${secs(o.forS)}, but no heart rate came."
        ShareWhy.STOPPED -> "No heart rate from your band for ${secs(o.forS)} while linked. If it is on your wrist and charged, Share heart rate may have gone off."
        ShareWhy.NO_SERVICE -> "Linked, but your band offers no heart rate to other apps right now."
        ShareWhy.ADVERT -> "Your band is nearby but not sharing heart rate."
    }

    /** "45 s" under 2 minutes, else "3 min" / "1 h 5 m". */
    private fun secs(s: Int): String = if (s < 120) "$s s" else Fmt.durS(s.toLong())

    // ---------------------------------------------------------------- W8 sync nudge

    /** The newest synced record overall and by type, as BandDay keeps them. */
    fun syncAges(h: BandDay?): List<SyncAge> {
        if (h == null) return emptyList()
        val sleep = h.sleepEnd ?: h.sleeps.maxOfOrNull { it.end }
        return listOf(
            SyncAge("Newest record", h.newest?.toEpochMilli()),
            SyncAge("Steps", h.stepsNewest?.toEpochMilli()),
            SyncAge("Heart rate", h.hrNewest?.toEpochMilli()),
            SyncAge("Sleep", sleep?.toEpochMilli()),
            SyncAge("Resting heart rate", h.restAt?.toEpochMilli()),
        )
    }

    fun stale(newest: Long?, now: Long): Boolean = newest != null && now - newest > STALE_MS

    /** "Fresh as of 14:05" for a synced card when the newest record is over 2 h old; null otherwise. */
    fun fresh(newest: Long?, now: Long, zone: ZoneId): String? = if (stale(newest, now)) "Fresh as of ${stamp(newest!!, now, zone)}" else null

    /**
     * The band chip's note, the most urgent first: off the wrist (linked, no skin contact), a low battery read while not
     * linked (the chip shows a linked band's own), a sync over 2 h old. Null = the chip's own words.
     */
    fun chipNote(connected: Boolean, contact: Boolean?, battery: Int?, batteryAt: Long, newest: Long?, now: Long): Pair<String, Boolean>? = when {
        connected && contact == false -> "Air · not on wrist" to true
        !connected && battery != null && battery < CHIP_LOW && now - batteryAt <= BATTERY_FRESH_MS -> "Air · battery ${Fmt.pct(battery)}" to true
        stale(newest, now) -> "Air · synced ${ago(newest!!, now)}" to true
        else -> null
    }
}

enum class WakeKind { ALARM, BEFORE, AFTER, NONE }

/** P2 / P12: one morning (the day the night ended). */
data class Morning(
    val date: LocalDate, val wake: Instant, val alarmAt: Long?, val kind: WakeKind?, val stage: String?, val rem: Int?,
    val outOfBed: Int?, val firstUse: Long?,
)

data class RemCompare(val alarmAvg: Double, val nAlarm: Int, val naturalAvg: Double, val nNatural: Int) {
    /** Minutes less REM on alarm mornings (negative = more). */
    val less: Double get() = naturalAvg - alarmAvg
}

enum class CheckItem(val label: String) { BATTERY("Battery"), SYNC("Last sync"), WRIST("On your wrist"), SHARING("Share heart rate") }
enum class CheckState { OK, FIX, UNKNOWN }
/** [text] = the row's facts; [say] = the sentence for the summary and the notification. */
data class CheckLine(val item: CheckItem, val state: CheckState, val text: String, val say: String = text)

/** P17: the four checks in order; [fix] = the first that needs fixing. */
data class DataCheck(val lines: List<CheckLine>) {
    val fix: CheckLine? get() = lines.firstOrNull { it.state == CheckState.FIX }
    val summary: String get() = fix?.say ?: if (lines.all { it.state == CheckState.OK }) "Tonight's data will be complete" else "Nothing to fix that Air Live can see"
}

class CheckIn(
    val now: Long, val zone: ZoneId, val battery: Int?, val batteryAt: Long, val newest: Long?, val hcRead: Boolean,
    val connected: Boolean, val liveBeat: Boolean, val contact: Boolean?, val hrNewest: Long?, val share: ShareOff?,
)

enum class ShareWhy { NEVER, STOPPED, NO_SERVICE, ADVERT }
data class ShareOff(val why: ShareWhy, val forS: Int)

data class SyncAge(val what: String, val at: Long?)

// ---------------------------------------------------------------- what the screens and U10 read

/** The evening plan from the app's state now (null = no alarm and fewer than 3 nights). */
fun eveOpportunity(s: UiState, now: Long, zone: ZoneId = ZoneId.systemDefault()): Opportunity? {
    val ins = s.insight
    // round 6 C-114: the day you are living (DayClock), as the brief and the bed nudge take it: one bedtime at 02:30 too
    val today = DayClock.dayOfMs(now, zone)
    // round 5 C-114: the brief's and the bed nudge's plan (Brief.bedPlan): the same nights, time to fall asleep and debt
    val ns = ins?.let { Brief.planNights(it.year, today, s.out.tags.tags.keys) }.orEmpty() // 6.0 C-76
    val fall = Brief.fall(s.lab.results, ns)
    val plan = Brief.bedPlan(ns, s.sleepNeed, ins?.debt?.owed, zone, fall)
    return Eve.opportunity(
        s.out.eve.nextAlarm, s.sleepNeed, fall, plan?.wakeMin, plan?.nights ?: 0, now, zone, plan?.extra ?: 0, plan?.owed ?: 0,
        ins?.let { Brief.upAt(it.year, today) }, // round 8 C-149
    )
}

/** P17 from the app's state now. */
fun eveCheck(s: UiState, now: Long, zone: ZoneId = ZoneId.systemDefault()): DataCheck {
    val e = s.out.eve
    val h = s.history
    return Eve.check(CheckIn(
        now = now, zone = zone, battery = e.battery, batteryAt = e.batteryAt, newest = h?.newest?.toEpochMilli(),
        hcRead = h != null, connected = s.connected, liveBeat = s.connected && s.bpm != null && s.hrStaleS < 10 && s.contact != false,
        contact = s.contact, hrNewest = h?.hrNewest?.toEpochMilli(), share = Eve.shareOf(s, now),
    ))
}

/** P17 / Y5 for U10's one notification a day: the one thing to fix tonight or now, null = nothing. */
fun dataAlert(s: UiState, nowMs: Long): String? {
    if (!s.out.eve.ready) return null
    Eve.shareOf(s, nowMs)?.let { return Eve.shareWords(it) + " To fix it: ${Eve.SHARE_TAPS}." }
    return eveCheck(s, nowMs).fix?.say
}
