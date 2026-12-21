package app.small.airlive

import android.content.Context
import android.net.Uri
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.3, fork PINGS: what reaches the wearer as a notification, a voice or a sound.
 *   H4  heart rate in the status bar: on Android 16 the recording's (or a heart test's) notification asks to become a
 *       Live Update, with the live bpm as its status bar chip.
 *   H21 interval rounds on the lock screen: on Android 16 the interval trainer (A9) shows as a progress bar cut into
 *       work and rest rounds; older phones get a plain progress bar in the same notification.
 *   H9  voice coach: the phone's own voice calls zone changes, each km and the time / distance / pace every few minutes
 *       during a recording.
 *   H10 morning brief and evening nudge: one notification each, at the times set.
 *   H13 smart reminders: charge the band, band not on the wrist, time for bed (move after an hour sitting is L1's).
 *   H15 smart wake window: an alarm at the window's end, earlier at the first light moment the band and the phone see.
 *   H16 sleep sounds made in code that fade out when the live heart rate has settled, or after a timer.
 * The logic below is pure (tested on made-up values); [Pings] runs it on the phone through PingDroid (OutPingAndroid.kt).
 */

// ---------------------------------------------------------------- switches and settings

object PingKeys {
    /** H4 and H21 are off until switched on (C-24: every Outside switch starts off), like the rest of the hub. */
    const val H4 = "h4.on"
    const val H21 = "h21.on"
    const val H9 = "h9.on"
    /** Default on ("0" = off). */
    const val H9_ZONE = "h9.zone"
    const val H9_SPLITS = "h9.splits"
    /** Minutes between time / distance / pace calls: 0 (off), 1, 5 (default) or 10. */
    const val H9_PACE = "h9.pace"
    /** Speak in Do Not Disturb too (default off: quiet). */
    const val H9_DND = "h9.dnd"
    const val H10_AM = "h10.am"
    const val H10_AM_AT = "h10.amAt"
    const val H10_PM = "h10.pm"
    const val H10_PM_AT = "h10.pmAt"
    const val H13_CHARGE = "h13.charge"
    const val H13_WRIST = "h13.wrist"
    const val H13_BED = "h13.bed"
    /** The window's end, minutes after midnight (default 07:00), its length (20 / 30 / 45, default 30), and while armed
     *  the end as epoch ms. */
    const val H15_END = "h15.end"
    const val H15_LEN = "h15.len"
    const val H15_ARMED = "h15.armed"
    const val H16_KIND = "h16.kind"
    /** "settle" (default) or a timer in minutes (15, 30, 45, 60). */
    const val H16_MODE = "h16.mode"

    const val AM_DEFAULT = 7 * 60 + 30
    const val PM_DEFAULT = 21 * 60 + 30
    const val END_DEFAULT = 7 * 60
    const val LEN_DEFAULT = 30
    val PACES = listOf(0, 1, 5, 10)
    val LENS = listOf(20, 30, 45)
    val TIMERS = listOf(15, 30, 45, 60)

    /** A switch with a default ("1" on, "0" off, missing = [def]). */
    fun flag(p: Map<String, String>, key: String, def: Boolean): Boolean = p[key]?.let { it == "1" } ?: def

    fun int(p: Map<String, String>, key: String, def: Int): Int = p[key]?.toIntOrNull() ?: def

    /**
     * Round 5 C-61: the morning brief's time: the one you set, else 30 minutes after your usual wake ([plan], the board's
     * usual over its nights), so it never lands in your sleep and says "last night not synced yet"; 07:30 without a plan.
     */
    fun amAt(p: Map<String, String>, plan: BedPlan?): Int =
        p[H10_AM_AT]?.toIntOrNull() ?: (plan?.let { morningWake(it) } ?: keptWake(p))?.let { Math.floorMod(it + 30, 1440) } ?: AM_DEFAULT

    /**
     * Round 7 C-159: with no plan yet (a restart, or a cold start from another alarm, arms the brief before the insights
     * exist) the usual wake the app keeps for the closed-app path ([EveKeys.PLAN]), so such a re-arm never moves the brief
     * to 07:30, inside a 13:30 waker's sleep. Null with nothing kept.
     */
    fun keptWake(p: Map<String, String>): Int? = Eve.keptPlan(p[EveKeys.PLAN])?.wakeMin

    /** Round 6 C-148: a phone alarm moves the morning brief only when it rings in the morning ([inMorning]); a 15:00 alarm
     *  never sends a second "morning brief" at 15:30 for a 07:00 wake: the usual wake stands. */
    fun morningWake(plan: BedPlan): Int? = if (!plan.alarm || inMorning(plan.wakeMin, plan.usualWakeMin)) plan.wakeMin else plan.usualWakeMin
    val MORNING = 3 * 60 until 12 * 60

    /**
     * Round 7 C-159: their morning follows their plan: within 3 h ([Brief.NEAR_WAKE_MIN]) of the usual wake ([usualWakeMin]),
     * so a 12:30 alarm moves the brief to 13:00 for a 13:30 wake; and, as before, 03:00 to 12:00 ([MORNING]), so for a 07:00
     * wake nothing changes (a 10:30 lie-in alarm still moves it, never leaving a 07:30 brief in their sleep).
     */
    fun inMorning(clockMin: Int, usualWakeMin: Int?): Boolean {
        val m = Math.floorMod(clockMin, 1440)
        if (m in MORNING) return true
        val gap = Math.floorMod(m - (usualWakeMin ?: return false), 1440)
        return min(gap, 1440 - gap) <= Brief.NEAR_WAKE_MIN
    }

    /** Round 6 C-148: the day the morning brief last went out ("yyyy-mm-dd"), so a re-arm never skips today's. */
    const val H10_AM_SENT = "h10.amSent"

    /** "07:30" from minutes after midnight (any value, wrapped into the day). */
    fun clock(min: Int): String { val m = Math.floorMod(min, 1440); return String.format(Locale.US, "%02d:%02d", m / 60, m % 60) }
}

// ---------------------------------------------------------------- H4 status bar chip

object LiveNote {
    /** The extra Android 16 reads for "this ongoing notification asks to be promoted" (what NotificationCompat's
     *  setRequestPromotedOngoing writes; the compile SDK's Notification.Builder has no setter for it yet). */
    const val PROMOTE_EXTRA = "android.requestPromotedOngoing"

    /** The chip's text: the live bpm, or nothing (the chip then shows only the app's icon) when no fresh beat. */
    fun chip(bpm: Int?, fresh: Boolean): String? = if (fresh && bpm != null) "$bpm bpm" else null

    /** Asked only on Android 16+, with the switch on, for something the wearer started (a recording or a heart test). */
    fun promote(sdk: Int, on: Boolean, userStarted: Boolean): Boolean = sdk >= 36 && on && userStarted
}

// ---------------------------------------------------------------- H21 interval rounds

/** One stretch of the rounds bar: its seconds, work or rest, and whether it is the one running now. */
data class RoundSeg(val secs: Int, val work: Boolean, val current: Boolean)

data class Rounds(
    val segs: List<RoundSeg>,
    /** Seconds from the bar's start to now, and the bar's length. */
    val progress: Int,
    val max: Int,
    /** Where each round after the first starts on the bar (seconds). */
    val points: List<Int>,
    val chip: String,
    val title: String,
    val text: String,
)

object RoundsNote {
    /** The bar keeps the newest 12 stretches (6 rounds). */
    const val KEEP = 12
    /** A phase with nothing before it to go by is drawn 60 s long until it runs longer. */
    const val GUESS_S = 60

    /**
     * The interval trainer's rounds as a bar: every finished work and rest phase at its real length, then the phase
     * running now at the longer of its time so far and the middle of the earlier phases of its kind (so the bar fills as
     * the heart heads for the number). Null while the trainer has no targets or is done.
     */
    fun of(r: IntervalRun): Rounds? {
        if (r.bad != null || r.done || r.work == 0) return null
        val done = ArrayList<RoundSeg>()
        for (i in 0 until max(r.works.size, r.rests.size)) {
            r.works.getOrNull(i)?.let { done += RoundSeg(it.coerceAtLeast(1), work = true, current = false) }
            r.rests.getOrNull(i)?.let { done += RoundSeg(it.coerceAtLeast(1), work = false, current = false) }
        }
        val work = r.phase == IntervalPhase.WORK
        val same = if (work) r.works else r.rests
        val guess = median(same) ?: GUESS_S
        val now = r.phaseSecs.coerceAtLeast(0)
        val cur = RoundSeg(max(max(now, guess), 1), work, current = true)
        val kept = done.takeLast(KEEP - 1) + cur
        val before = kept.dropLast(1).sumOf { it.secs }
        val total = before + cur.secs
        val points = ArrayList<Int>()
        var at = 0
        kept.forEachIndexed { i, sg -> if (i > 0 && sg.work) points += at; at += sg.secs }
        val phase = if (work) "work" else "rest"
        val title = "Round ${r.round} · " + if (work) "work to ${r.work}" else "rest to ${r.rest}"
        val text = (if (r.bpm != null && r.noReadingS < 5) "${r.bpm} bpm · " else "waiting for the band's beat · ") +
            "${TrackMath.clock(now.toLong())} in this $phase · ${TrackMath.clock(r.secs.toLong())} in all"
        return Rounds(kept, (before + now).coerceAtMost(total), total, points, "R${r.round} $phase", title, text)
    }

    private fun median(v: List<Int>): Int? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}

// ---------------------------------------------------------------- H9 voice coach

data class CoachCfg(val zone: Boolean = true, val splits: Boolean = true, val paceMin: Int = 5)

/** One second of a recording as the coach sees it. */
data class CoachIn(
    val t: Long,
    val recordS: Long,
    /** The band's bpm only when fresh (under 3 s old). */
    val bpm: Int?,
    val zone: Int?,
    val splits: List<Split>,
    val distM: Double?,
    val movingS: Long?,
)

/**
 * The voice coach's planner: zone changes held 20 s, each finished km with its time and average heart rate, and the
 * time / distance / average pace / heart every [CoachCfg.paceMin] minutes. At most one call every 15 s: a km call waits
 * its turn and is never dropped, a newer zone call replaces an older waiting one, a time call more than 60 s late is
 * dropped. All numbers come from the recording (GPS) and the band.
 */
class Coach(private val cfg: CoachCfg) {
    companion object {
        const val HOLD_MS = 20_000L
        const val GAP_MS = 15_000L
        const val STALE_MS = 60_000L
        const val MIN_DIST_M = 100.0

        fun zoneLine(zone: Int, bpm: Int): String = if (zone == 0) "Below zone 1, heart $bpm" else "Zone $zone, heart $bpm"

        fun splitLine(s: Split): String = "Kilometre ${s.km}, ${dur(s.secs)}." + (s.avgBpm?.let { " Average heart $it." } ?: "")

        fun paceLine(i: CoachIn): String {
            val parts = ArrayList<String>()
            val m = i.recordS / 60
            parts += "$m minute${if (m == 1L) "" else "s"}."
            val d = i.distM
            if (d != null && d >= MIN_DIST_M) {
                parts += String.format(Locale.US, "%.1f kilometres,", d / 1000).replace(".0 ", " ")
                val secs = (i.movingS?.takeIf { it > 0 } ?: i.recordS).toDouble()
                parts += "average pace ${dur((secs * 1000 / d).roundToInt().toLong())} per kilometre."
            }
            i.bpm?.let { parts += "Heart $it." }
            return parts.joinToString(" ")
        }

        /** Spoken time: "5 minutes 41", "48 seconds", "1 hour 2 minutes". */
        fun dur(secs: Long): String {
            val h = secs / 3600; val m = (secs % 3600) / 60; val s = secs % 60
            return when {
                h > 0 -> "$h hour${if (h == 1L) "" else "s"} $m minute${if (m == 1L) "" else "s"}"
                m > 0 -> "$m minute${if (m == 1L) "" else "s"}" + if (s > 0) " $s" else ""
                else -> "$s seconds"
            }
        }
    }

    private var lastCallAt = Long.MIN_VALUE / 2
    private var saidZone: Int? = null
    private var candZone: Int? = null
    private var candSince = 0L
    private var splitsSaid = 0
    private var nextPaceS = cfg.paceMin * 60L
    private var waitZone: String? = null
    private val waitSplits = ArrayDeque<String>()
    private var waitPace: Pair<Long, String>? = null

    /** Feed one second; returns the line to speak now, if any. */
    fun feed(i: CoachIn): String? {
        if (cfg.zone && i.zone != null && i.bpm != null) {
            if (i.zone != candZone) { candZone = i.zone; candSince = i.t }
            else if (i.t - candSince >= HOLD_MS && i.zone != saidZone) { saidZone = i.zone; waitZone = zoneLine(i.zone, i.bpm) }
        }
        val full = i.splits.filter { !it.partial }
        if (cfg.splits) while (splitsSaid < full.size) { waitSplits.addLast(splitLine(full[splitsSaid])); splitsSaid++ }
        else splitsSaid = full.size
        if (cfg.paceMin > 0 && i.recordS >= nextPaceS) {
            waitPace = i.t to paceLine(i)
            while (nextPaceS <= i.recordS) nextPaceS += cfg.paceMin * 60L
        }
        waitPace?.let { if (i.t - it.first > STALE_MS) waitPace = null }
        if (i.t - lastCallAt < GAP_MS) return null
        val out = waitSplits.removeFirstOrNull() ?: waitZone?.also { waitZone = null } ?: waitPace?.second?.also { waitPace = null }
        if (out != null) lastCallAt = i.t
        return out
    }
}

// ---------------------------------------------------------------- H10 morning brief and evening nudge, H13 bedtime

data class BriefText(val title: String, val text: String)

/** Tonight's bedtime that clears some sleep debt: wake at the usual time with the need, plus up to an hour of the debt,
 *  plus the usual minutes awake in bed. Times are minutes after midnight. */
/**
 * Tonight's bedtime. Round 5 C-113 / C-114: [alarm] = the wake is the phone's alarm (due within 20 h), else the usual wake;
 * [a19] = [awake] is the usual time to fall asleep from your tests (A19), else the usual minutes awake in bed.
 */
data class BedPlan(
    val bedMin: Int, val wakeMin: Int, val need: Int, val extra: Int, val awake: Int, val nights: Int, val owed: Int,
    val alarm: Boolean = false, val a19: Boolean = false,
    /** Round 6 C-148: the usual wake when [alarm] put the phone's alarm in [wakeMin] (the morning brief follows a morning alarm only). */
    val usualWakeMin: Int? = null,
    /** Round 7 C-171: the phone's alarm alone, under 3 nights ([Brief.alarmOnly]): no usual wake or debt hour yet, and
     *  [awake] only when the fall-asleep timer gives it ([a19]), else none added. [nights] = the nights so far. */
    val alarmOnly: Boolean = false,
) {
    val bed: String get() = PingKeys.clock(bedMin)
    val wake: String get() = PingKeys.clock(wakeMin)

    fun line(): String = "In bed by $bed to wake at $wake" + if (alarm) " (your alarm)" else ""

    /** "your usual 14 min to fall asleep" / "your usual 20 min awake in bed". */
    fun awakeWords(): String = "your usual ${d(awake)} " + if (a19) "to fall asleep" else "awake in bed"

    /** Round 7 C-171: a time to fall asleep is in the plan (an alarm-only plan has one only from the timer). */
    val hasFall: Boolean get() = !alarmOnly || a19 || awake > 0

    /** Round 7 C-171: what an alarm-only plan leaves out, and when it joins. */
    fun onlyWords(): String =
        "Alarm only: your usual wake and sleep debt join the plan at ${Brief.MIN_NIGHTS} nights from your band in the last ${Brief.PLAN_DAYS} days ($nights so far)."

    fun how(): String = if (alarmOnly) {
        "Your alarm ($wake), minus your need (${d(need)})" + (if (hasFall) " and ${awakeWords()}" else "; no time to fall asleep is added yet") +
            ". " + onlyWords() + " Worked out on this phone."
    } else (if (alarm) "Your alarm ($wake)" else "Your usual wake time over $nights nights ($wake)") + ", minus your need (${d(need)})" +
        (if (extra > 0) ", ${d(extra)} of your ${d(owed)} sleep debt" else "") +
        " and ${awakeWords()}. Worked out on this phone from your band's nights."

    /** "8 h" rather than "8 h 0 m". */
    private fun d(min: Int): String = if (min >= 60 && min % 60 == 0) "${min / 60}\u00A0h" else Fmt.dur(min)
}

object Brief {
    const val NIGHTS = 14
    const val MIN_NIGHTS = 3
    /** 6.0 C-76: the bedtime plan's window, the Sleep board's usual (the 30 nights before today's). */
    const val PLAN_DAYS = 30
    const val EXTRA_MAX = 60

    /**
     * Tonight's bedtime from the nights in [nights] (the board's own, [planNights]): the usual wake time, the median
     * minutes awake in bed (in bed minus asleep, 0 to 120), up to an hour of the debt. Null under 3 nights.
     * 6.0 C-76: the usual wake is [Insights.usualNight]'s: bedtimes laid out on their circular run, each wake = its bedtime
     * plus its time in bed, the middle of those. Folding wakes at noon broke a spread from 11:00 to 13:30 (13:25 or 00:00).
     */
    fun bedPlan(nights: List<Sleep>, need: Int, owed: Int?, zone: ZoneId, fall: Fall? = null): BedPlan? {
        val ns = nights.sortedBy { it.end }.takeLast(PLAN_DAYS)
        if (ns.size < MIN_NIGHTS) return null
        val beds = Insights.unwrap(ns.map { Insights.bedMin(it, zone) })
        val wake = Math.floorMod(med(beds.indices.map { beds[it] + ns[it].inBed }) + 720, 1440)
        // round 5 C-114: the one time to fall asleep ([fall], from [fall]: your tests first), as Tonight and Sleep debt use it
        val awake = fall?.min ?: med(ns.map { (it.inBed - it.asleep).coerceIn(0, 120) })
        val extra = min(owed ?: 0, EXTRA_MAX).coerceAtLeast(0)
        val bed = Math.floorMod(wake - need - extra - awake, 1440)
        return BedPlan(bed, wake, need, extra, awake, ns.size, owed ?: 0, a19 = fall?.a19 == true)
    }

    /** Round 5 C-114: the plan's time to fall asleep: the A19 tests' median (3 or more), else the plan nights' minutes awake in bed. */
    fun fall(results: List<LabResult>, nights: List<Sleep>): Fall? =
        Eve.fallAsleep(results, emptyList())?.takeIf { it.a19 }
            ?: nights.sortedBy { it.end }.takeLast(PLAN_DAYS).takeIf { it.size >= MIN_NIGHTS }?.let { ns -> Fall(med(ns.map { (it.inBed - it.asleep).coerceIn(0, 120) }), false, ns.size) }

    /** Round 5 C-113: the phone's next alarm counts as tonight's wake only when it is due within this long. */
    const val ALARM_MS = 20 * 3_600_000L
    /** Round 6 C-149: an alarm due sooner than the sleep need is tonight's wake only within this many minutes of the usual wake. */
    const val NEAR_WAKE_MIN = 180

    /**
     * Round 6 C-149: the phone's next alarm as tonight's wake, or null. Due within 20 h ([ALARM_MS]) and either far enough
     * off to leave room for the sleep need, or (a late night) within 3 h of the usual wake; without a usual wake, a sooner
     * alarm counts only in the morning (03:00-12:00). A nap or daytime alarm due sooner than the need is never tonight's
     * wake, so lights out is never "8 h 29 m ago" because of it.
     * Round 7 C-149: "the usual wake" is the one next coming ([nextAt] from [now]), so a sooner alarm is tonight's wake only
     * before the user is up: once today's usual wake has passed, a 09:30 alarm at 08:00 (07:00 wake) or a 16:00 alarm at 14:00
     * (13:30 wake) is a reminder, never "lights out 07:05, 6 h 55 m ago"; tomorrow's usual wake stands.
     * Round 8 C-149: and once the user is up from a night that ended after the alarm's lights out ([upAt]: the end of the night
     * that ended today, [upFrom]), the user woke before it: up at 11:00 with a 13:00 alarm still set is not "lights out 04:05,
     * 6 h 55 m ago". Still up at 03:00 with a 12:30 alarm (no night since) keeps the alarm (the late night round 6 kept).
     */
    fun tonightAlarm(alarm: Long?, needMin: Int, usualWakeMin: Int?, now: Long, zone: ZoneId, upAt: Long? = null): Long? {
        val a = alarm?.takeIf { it > now && it - now <= ALARM_MS } ?: return null
        if (a - now >= needMin * 60_000L) return a
        if (upFrom(upAt, now, a, needMin)) return null
        if (usualWakeMin != null) return a.takeIf { Math.abs(it - nextWake(now, usualWakeMin, zone, upAt, needMin)) <= NEAR_WAKE_MIN * 60_000L }
        val z = Instant.ofEpochMilli(a).atZone(zone)
        return a.takeIf { z.hour * 60 + z.minute in PingKeys.MORNING }
    }

    /**
     * Round 8 C-149: the user is up from the night that wakes at [wake]: last night ended ([upAt], now or before) after that
     * wake's lights out ([wake] less the need). A short night counts only once it settled (DayMath.pickNight).
     */
    fun upFrom(upAt: Long?, now: Long, wake: Long, needMin: Int): Boolean = upAt != null && upAt <= now && upAt > wake - needMin * 60_000L

    /**
     * Round 8 C-149: the usual wake ([clockMin]) still to come: the one next coming ([nextAt]), or the day after when the user is
     * already up from it ([upFrom]: up early at 11:00 before a 13:30 usual wake, its lights out 05:30 is not "5 h 30 m ago").
     */
    fun nextWake(now: Long, clockMin: Int, zone: ZoneId, upAt: Long?, needMin: Int): Long {
        val w = nextAt(now, clockMin, zone)
        return if (upFrom(upAt, now, w, needMin)) nextAt(w + 60_000L, clockMin, zone) else w
    }

    /** Round 8 C-149: the end of the night that ended on [today] (the user is up from it), as [lastNight] picks it; null = none yet. */
    fun upAt(days: List<DayRec>, today: LocalDate): Long? = lastNight(days, today)?.second?.end?.toEpochMilli()

    /**
     * Round 5 C-113 / C-114: [plan] with the phone's alarm as the wake when one is due within 20 h ([ALARM_MS]): a Monday
     * alarm on a Friday evening is not tonight's. The brief, the bed nudge, Tonight and Sleep debt all show this plan.
     * Round 8 C-149: [upAt] as [tonightAlarm].
     */
    fun withAlarm(plan: BedPlan?, alarm: Long?, now: Long, zone: ZoneId, upAt: Long? = null): BedPlan? {
        plan ?: return null
        val a = tonightAlarm(alarm, plan.need, plan.usualWakeMin ?: plan.wakeMin, now, zone, upAt) ?: return plan
        val z = Instant.ofEpochMilli(a).atZone(zone)
        val wake = z.hour * 60 + z.minute
        return plan.copy(wakeMin = wake, bedMin = Math.floorMod(wake - plan.need - plan.extra - plan.awake, 1440), alarm = true, usualWakeMin = plan.usualWakeMin ?: plan.wakeMin)
    }

    /**
     * Round 7 C-171: tonight's plan from the phone's alarm alone, under 3 nights (no usual wake or debt hour yet): the
     * lights out Tonight shows ([Eve.opportunity]: the alarm − the need − the time to fall asleep when known), so the brief,
     * the bed nudge and Tonight give one plan, and say it is the alarm's alone ([BedPlan.onlyWords]). Null without an alarm
     * that is tonight's wake ([tonightAlarm] with no usual wake: far enough off for the need, or a sooner one in the morning).
     */
    fun alarmOnly(alarm: Long?, need: Int, fall: Fall?, nights: Int, now: Long, zone: ZoneId, upAt: Long? = null): BedPlan? {
        val a = tonightAlarm(alarm, need, null, now, zone, upAt) ?: return null
        val z = Instant.ofEpochMilli(a).atZone(zone)
        val wake = z.hour * 60 + z.minute
        val awake = fall?.min ?: 0
        return BedPlan(Math.floorMod(wake - need - awake, 1440), wake, need, 0, awake, nights, 0, alarm = true, a19 = fall?.a19 == true, alarmOnly = true)
    }

    /** Round 5 C-114: tonight's one plan from the app's state ([today] = the day on view, by the day's end). */
    fun tonight(s: UiState, today: LocalDate, now: Long, zone: ZoneId): BedPlan? {
        val ins = s.insight ?: return null
        val ns = planNights(ins.year, today, s.out.tags.tags.keys)
        val fall = fall(s.lab.results, ns)
        // round 7 C-171: under 3 nights, the alarm's own plan, the one Tonight shows (eveOpportunity), never "no plan"
        val up = upAt(ins.year, today) // round 8 C-149: woke before the alarm
        return withAlarm(bedPlan(ns, s.sleepNeed, ins.debt?.owed, zone, fall), s.out.eve.nextAlarm, now, zone, up)
            ?: alarmOnly(s.out.eve.nextAlarm, s.sleepNeed, fall, ns.size, now, zone, up)
    }

    /**
     * 6.0 C-61: last night = the main sleep that ended on [today] (DayClock), as the Sleep tab's [LastNight] picks it.
     * Never the night before last: before last night syncs the brief says so.
     */
    fun lastNight(days: List<DayRec>, today: LocalDate): Pair<LocalDate, Sleep>? =
        days.lastOrNull { it.date == today && it.night != null }?.let { it.date to it.night!! }

    /** The nights the bedtime plan uses: the main sleep of each of the last 14 days. */
    fun nights(days: List<DayRec>, today: LocalDate): List<Sleep> =
        days.filter { it.night != null && !it.date.isAfter(today) && it.date.isAfter(today.minusDays(NIGHTS.toLong())) }.mapNotNull { it.night }

    /** 6.0 C-76: the nights the bedtime plan uses: the Sleep board's usual nights ([Insights.usualNights]: the 30 nights
     *  before today's, tagged days out), so Tonight's usual wake is the board's usual wake. */
    fun planNights(days: List<DayRec>, today: LocalDate, skip: Set<LocalDate> = emptySet()): List<Sleep> =
        Insights.usualNights(days, today, skip).mapNotNull { it.night }

    /** One more line from the app's own insights, in this order: off-day signs, back to normal, sleep debt, the advice's
     *  first reason, the rhythm. Each number is the insight's own. */
    fun insightLine(ins: Ins): String? {
        ins.offDay?.takeIf { it.signs.isNotEmpty() }?.let { return "Off-day signs: " + it.signs.take(2).joinToString("; ") + "." }
        ins.backNormal?.takeIf { it.back }?.let { return "Back to your normal after ${it.days} day${if (it.days == 1) "" else "s"}." }
        ins.debt?.takeIf { it.owed > 0 }?.let { return "Sleep debt ${Fmt.dur(it.owed)} over ${it.nights} nights." }
        ins.advice?.reasons?.firstOrNull()?.let { return "Why: $it." }
        ins.rhythm?.let { return "Bedtime spread ${it.bedSd} min over ${it.nights.size} nights." } // 6.0 C-73: the real count
        return null
    }

    /** Round 7 P-110: the morning brief's title while the ratings are due ([rateFirst]), after last night's sleep. */
    const val RATE_FIRST = "Rate how you feel first"

    /**
     * Round 7 P-110: U2's five morning ratings are due: ClearBoard's guessAsk rule (today's readiness in, in their morning
     * ([rateWindow]), not switched off or skipped today, today not rated yet). Meanwhile the morning brief and the widget
     * hold the readiness score and its words back ([RATE_FIRST], [LiveSnap.RATE_FIRST]), so the guess is never made after
     * seeing the score. Round 8 C-176: [year] = the day lines, for the end of today's night.
     */
    fun rateFirst(o: OutUi, r: Readiness?, now: Long, zone: ZoneId, year: List<DayRec>? = null): Boolean {
        val today = DayClock.dayOfMs(now, zone)
        return r != null && r.date == today && rateWindow(o, year, today, now, zone) && !o.on(BoardKeys.U2_OFF) &&
            o.pref(BoardKeys.U2_SKIP) != today.toString() && o.board.guesses.none { it.date == today }
    }

    /**
     * Round 8 C-176: how long the morning ratings stay due from their wake. Round 9 P-129: 5 h, the hold a 07:00 waker had
     * before (07:00 to noon; their 13:30 wake 13:30 to 18:30). Round 8 kept the clock window's 9 h (03:00 to noon, which
     * began while the user slept) as a length from waking, so the score was held to 16:00.
     */
    const val RATE_MIN = 5 * 60

    /**
     * Round 8 C-176: their morning, when the ratings are asked: from the end of the night that ended on [today] (the lived day,
     * [upAt]), or before it syncs from their usual wake that day ([PingKeys.keptWake]), for [RATE_MIN]. Round 7 asked from 03:00
     * to noon on the clock: never for their 13:30 wake (and with a 04:00 day end only at 03:00-03:59, for a morning not yet
     * come). With neither a night nor a usual wake yet: 03:00 to noon, as before.
     */
    fun rateWindow(o: OutUi, year: List<DayRec>?, today: LocalDate, now: Long, zone: ZoneId): Boolean {
        val from = year?.let { upAt(it, today) } ?: PingKeys.keptWake(o.prefs)?.let { w ->
            val start = DayClock.startMs(today, zone)
            val at = today.atStartOfDay(zone).plusMinutes(Math.floorMod(w, 1440).toLong()).toInstant().toEpochMilli()
            if (at < start) today.plusDays(1).atStartOfDay(zone).plusMinutes(Math.floorMod(w, 1440).toLong()).toInstant().toEpochMilli() else at
        } ?: return Instant.ofEpochMilli(now).atZone(zone).hour in 3 until 12
        return now >= from && now < from + RATE_MIN * 60_000L
    }

    /**
     * The morning brief: readiness and what it means, last night's sleep and score, one insight. Null with nothing to say.
     * Round 7 P-110: while the ratings are due ([rateFirst]), last night's sleep and "Rate how you feel first", with no
     * readiness score, call or insight line (off-day signs and the call's reasons give the score away).
     */
    fun morning(ins: Ins?, night: Pair<LocalDate, Sleep>?, zone: ZoneId, rateFirst: Boolean = false): BriefText? {
        val r = ins?.readiness
        val slept = night?.let { "Last night: ${Fmt.dur(it.second.asleep)} asleep" }
        val hold = rateFirst && r != null
        val title = if (hold) listOfNotNull(slept, RATE_FIRST).joinToString(" · ")
            else r?.let { "Readiness ${it.score} · " + (readinessWords(ins.advice, it)?.first ?: it.label.lowercase()) } ?: slept ?: return null
        val parts = ArrayList<String>()
        night?.second?.let { n ->
            val span = "${hm(n.start, zone)}–${hm(n.end, zone)}"
            val sc = ins?.sleepScore?.takeIf { s -> s.date == night.first }?.score
            parts += "Slept ${Fmt.dur(n.asleep)} ($span)" + (sc?.let { ", sleep score $it" } ?: "") + "."
        }
        if (night == null && r != null) parts += "${LastNight.NOT_SYNCED}." // 6.0 C-61: never an older night as last night
        if (hold) {
            parts += "Open Air Live and rate how you feel (10 seconds); your readiness shows after."
        } else {
            if (r != null) readinessWords(ins.advice, r)?.second?.let { parts += it }
            ins?.let { insightLine(it) }?.let { parts += it }
        }
        return BriefText(title, parts.joinToString(" ").ifEmpty { "Your band's night is not in yet; it shows once Google Health syncs." })
    }

    /** The evening nudge: the bedtime that clears the debt (or says what it needs). Round 7 C-171: an alarm-only plan says so. */
    fun evening(plan: BedPlan?, nights: Int): BriefText = when {
        plan == null -> BriefText("Bedtime", "A bedtime plan needs $MIN_NIGHTS nights from your band in the last $PLAN_DAYS days ($nights so far).")
        plan.alarmOnly -> BriefText(plan.line(), "That gives your ${Fmt.dur(plan.need)} asleep" + (if (plan.hasFall) ", with ${plan.awakeWords()}" else "") + ". " + plan.onlyWords())
        else -> BriefText(
            plan.line(),
            (if (plan.extra > 0) "That is ${Fmt.dur(plan.need)} asleep plus ${Fmt.dur(plan.extra)} of your ${Fmt.dur(plan.owed)} sleep debt" else "That gives your ${Fmt.dur(plan.need)} asleep") +
                ", with ${plan.awakeWords()}.",
        )
    }

    /** H13: the bedtime reminder, 15 minutes before. Round 7 C-171: an alarm-only plan says so. */
    fun bedNudge(plan: BedPlan): BriefText = BriefText("Bed in 15 minutes", plan.line() + when {
        plan.alarmOnly -> ". " + plan.onlyWords()
        plan.extra > 0 -> "; that clears ${Fmt.dur(plan.extra)} of sleep debt."
        else -> "."
    })

    /** The next epoch ms at [clockMin] after [now] (today if still ahead, else tomorrow). */
    /**
     * Round 6 C-148: when the morning brief is due. Today's time while it is ahead; once it has passed, today's brief still
     * goes out (a minute from now) when it has not gone out today ([sentOn]) and its time is under [AM_LATE_MS] ago: an
     * inexact alarm still pending, a re-arm on app open or a time moved earlier never pushes it to tomorrow. Else tomorrow's.
     * Round 7 C-148: a brief already sent today ([sentOn]) is never sent again today, whatever moved its time: a 10:00
     * alarm set at 08:00 after the 07:30 brief gives tomorrow's, never a second "morning brief" at 10:30.
     */
    fun amNext(now: Long, clockMin: Int, zone: ZoneId, sentOn: LocalDate?): Long {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val m = Math.floorMod(clockMin, 1440).toLong()
        if (!amDue(sentOn, d)) return d.plusDays(1).atStartOfDay(zone).plusMinutes(m).toInstant().toEpochMilli()
        val at = d.atStartOfDay(zone).plusMinutes(m).toInstant().toEpochMilli()
        return if (at <= now && now - at < AM_LATE_MS) now + 60_000L else nextAt(now, clockMin, zone)
    }

    /** Round 7 C-148: today's ([today], the calendar day the sent mark is written in) morning brief may still go out: not sent today yet. */
    fun amDue(sentOn: LocalDate?, today: LocalDate): Boolean = sentOn != today
    const val AM_LATE_MS = 3 * 3_600_000L

    fun nextAt(now: Long, clockMin: Int, zone: ZoneId): Long {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val m = Math.floorMod(clockMin, 1440)
        val today = d.atStartOfDay(zone).plusMinutes(m.toLong()).toInstant().toEpochMilli()
        return if (today > now) today else d.plusDays(1).atStartOfDay(zone).plusMinutes(m.toLong()).toInstant().toEpochMilli()
    }

    private fun hm(t: Instant, zone: ZoneId): String { val z = t.atZone(zone); return String.format(Locale.US, "%02d:%02d", z.hour, z.minute) }

    // round 5 C-76: the board's median (Stats.median, rounded half up), so an even count gives the board's 12:03, not 12:02
    private fun med(v: List<Int>): Int = Stats.median(v.map { it.toDouble() })!!.roundToInt()
}

// ---------------------------------------------------------------- H13 smart reminders

enum class RemindKind { CHARGE, WRIST }

data class Remind(val kind: RemindKind, val title: String, val text: String)

/** What the reminders look at each second (made-up in tests). */
data class RemindIn(
    val t: Long,
    val zone: ZoneId,
    val connected: Boolean,
    val contact: Boolean?,
    /** Seconds since the band's last heart rate packet. */
    val staleS: Int,
    val battery: Int?,
    /** Bed and wake, minutes after midnight: no wrist reminder in between. */
    val bedMin: Int,
    val wakeMin: Int,
)

/**
 * H13: charge the band (its battery at 20 % or under while linked; once a day) and band not on the wrist (linked, but
 * no skin contact or no beat for 10 minutes while awake; once until it is worn again). Move after an hour sitting is
 * L1's still alert; time for bed is an alarm (Brief.bedNudge).
 */
class Reminders(private val charge: Boolean, private val wrist: Boolean) {
    companion object {
        const val LOW = 20
        const val OFF_MS = 10 * 60_000L

        fun asleepNow(t: Long, zone: ZoneId, bedMin: Int, wakeMin: Int): Boolean {
            val z = Instant.ofEpochMilli(t).atZone(zone)
            val m = z.hour * 60 + z.minute
            return if (bedMin <= wakeMin) m in bedMin until wakeMin else m >= bedMin || m < wakeMin
        }
    }

    var chargedDay: LocalDate? = null
    private var offSince: Long? = null
    private var offSent = false

    fun feed(i: RemindIn): List<Remind> {
        val out = ArrayList<Remind>()
        val day = Instant.ofEpochMilli(i.t).atZone(i.zone).toLocalDate()
        val b = i.battery
        if (charge && i.connected && b != null && b <= LOW && chargedDay != day) {
            chargedDay = day
            out += Remind(RemindKind.CHARGE, "Band at $b %", "Charge your band today so it keeps your heart rate and sleep.")
        }
        val off = i.connected && (i.contact == false || i.staleS >= 600)
        if (!off) { offSince = null; offSent = false }
        else {
            val since = offSince ?: i.t.also { offSince = it }
            if (wrist && !offSent && i.t - since >= OFF_MS && !asleepNow(i.t, i.zone, i.bedMin, i.wakeMin)) {
                offSent = true
                out += Remind(RemindKind.WRIST, "Band not on your wrist?", if (i.contact == false) "It reports no skin contact for 10 minutes." else "No heart rate from it for 10 minutes.")
            }
        }
        return out
    }
}

// ---------------------------------------------------------------- H15 smart wake window

/** Why the alarm rings; 4.9 P18 adds PROOF: rung again after a stop while the heart stayed at its sleeping level and the
 *  phone lay still (BedsideAndroid.kt). */
enum class WakeWhy { LIGHT, END, SNOOZE, PROOF }

/**
 * H15's light moment: inside the window, the live heart rate's 60-second average at least [RISE] bpm above the night's
 * settled level, with the phone moving in at least [MOVES] of those 60 seconds. The settled level is the lowest 5-minute
 * average since the window was armed, or the band's resting heart rate when that is lower. With no beat in the last
 * minute (link lost) there is no light moment: only the hard alarm at the window's end.
 */
class WakeDetector(private val startMs: Long, private val endMs: Long, private val rest: Int?) {
    companion object {
        const val RISE = 8
        const val MOVES = 3
        const val WIN_MS = 60_000L
        const val BASE_MS = 5 * 60_000L
        /** Phone motion: the acceleration's change from one sample to the next (m/s²). */
        const val MOVE_MS2 = 0.6
    }

    private val beats = ArrayDeque<Pair<Long, Int>>()
    private val five = ArrayDeque<Pair<Long, Int>>()
    private val moves = ArrayDeque<Long>()
    private var low: Double? = null
    var lightAt: Long? = null
        private set

    /** The settled level now (null until 5 minutes of beats or a resting value). */
    val base: Int? get() = listOfNotNull(low, rest?.toDouble()).minOrNull()?.roundToInt()

    fun beat(t: Long, bpm: Int) {
        if (bpm !in 25..240) return
        beats.addLast(t to bpm); five.addLast(t to bpm)
        while (beats.isNotEmpty() && t - beats.first().first > WIN_MS) beats.removeFirst()
        while (five.isNotEmpty() && t - five.first().first > BASE_MS) five.removeFirst()
        if (five.size >= 60 && t - five.first().first >= BASE_MS - 10_000L && t < startMs) {
            val avg = five.map { it.second }.average()
            low = low?.let { min(it, avg) } ?: avg
        }
    }

    /** A motion second (the change in acceleration was over [MOVE_MS2]). */
    fun moved(t: Long) {
        if (moves.lastOrNull()?.let { t - it < 1000 } == true) return
        moves.addLast(t)
        while (moves.isNotEmpty() && t - moves.first() > WIN_MS) moves.removeFirst()
    }

    /** Called each second: the light moment once it is seen inside the window, else null. */
    fun check(t: Long): Long? {
        lightAt?.let { return it }
        if (t < startMs || t >= endMs) return null
        while (beats.isNotEmpty() && t - beats.first().first > WIN_MS) beats.removeFirst()
        while (moves.isNotEmpty() && t - moves.first() > WIN_MS) moves.removeFirst()
        val b = base ?: return null
        if (beats.size < 30 || t - beats.last().first > 5_000L || t - beats.first().first < WIN_MS - 10_000L) return null
        if (beats.map { it.second }.average() < b + RISE) return null
        if (moves.size < MOVES) return null
        lightAt = t
        return t
    }
}

object WakePlan {
    /**
     * 5.1.3: the phone's motion counts only inside the window (the detector keeps its last minute), so the accelerometer
     * runs from a minute before the window opens to its end; before 5.1.3 it ran all night from arming.
     */
    fun motionNow(now: Long, startAt: Long, endAt: Long): Boolean = now >= startAt - 60_000L && now < endAt

    /** The window's (start, end) as epoch ms for an end at [endMin] after midnight, [len] minutes long: the next end
     *  more than [len] minutes ahead (so a window is never armed already half gone). */
    fun window(now: Long, endMin: Int, len: Int, zone: ZoneId): Pair<Long, Long> {
        var end = Brief.nextAt(now, endMin, zone)
        if (end - now < len * 60_000L) end = Brief.nextAt(end + 60_000L, endMin, zone)
        return (end - len * 60_000L) to end
    }
}

// ---------------------------------------------------------------- H16 sleep sounds that fade

/**
 * H16: the volume of the sleep sounds. "settle" mode fades out over 2 minutes once the live heart rate has settled to a
 * sleeping level (the fall-asleep timer's rule, A19: the 5-minute average at or under the band's resting heart rate,
 * held 10 minutes within 3 bpm), at 90 minutes at the latest; a timer fades out at its end. With no resting heart rate
 * from the band, "settle" falls back to 45 minutes.
 */
class SleepFade(private val t0: Long, private val timerMin: Int?, private val level: Int?) {
    companion object {
        const val FADE_MS = 2 * 60_000L
        const val MAX_MIN = 90
        const val FALLBACK_MIN = 45
    }

    private val sum = ArrayList<Long>()
    private val cnt = ArrayList<Int>()
    var fadeAt: Long? = null
        private set
    var settledAt: Long? = null
        private set

    /** The minutes the fade waits for at most (the timer, or 90 / 45 in settle mode). */
    val limitMin: Int get() = timerMin ?: if (level == null) FALLBACK_MIN else MAX_MIN

    fun beat(t: Long, bpm: Int) {
        if (t < t0 || bpm !in 25..240) return
        val k = ((t - t0) / 60_000).toInt()
        while (sum.size <= k) { sum += 0L; cnt += 0 }
        sum[k] += bpm.toLong(); cnt[k]++
    }

    /** Called each second: decides when the fade starts. */
    fun tick(t: Long) {
        if (fadeAt != null) return
        if (timerMin == null && level != null) {
            val done = ((t - t0) / 60_000).toInt().coerceAtLeast(0)
            val mins = (0 until done).map { k -> val c = cnt.getOrElse(k) { 0 }; if (c < AsleepTest.MIN_READS) null else (sum[k].toDouble() / c).roundToInt() }
            AsleepTest.settle(mins, level, MAX_MIN)?.takeIf { it.second }?.let { (m, _) ->
                settledAt = t0 + m * 60_000L
                fadeAt = t
                return
            }
        }
        if (t - t0 >= limitMin * 60_000L) fadeAt = t
    }

    /** 1 until the fade starts, then down to 0 over 2 minutes. */
    fun volume(t: Long): Float {
        val f = fadeAt ?: return 1f
        return (1f - (t - f).toFloat() / FADE_MS).coerceIn(0f, 1f)
    }

    fun over(t: Long): Boolean = fadeAt?.let { t - it >= FADE_MS } == true
}

// ---------------------------------------------------------------- the part

data class WakeUi(val startAt: Long, val endAt: Long, val ringing: WakeWhy? = null, val lightAt: Long? = null, val base: Int? = null, val snoozeTo: Long? = null)

data class SoundUi(val kind: SleepSound, val startAt: Long, val timerMin: Int?, val level: Int?, val fadeAt: Long? = null, val settledAt: Long? = null, val volume: Float = 1f)

/** The pings' live state for the screens. */
data class PingUi(
    val stamp: Long = 0L,
    /** H9: the last line the coach spoke and when. */
    val lastCall: String? = null,
    val lastCallAt: Long = 0L,
    /** False once the phone said it has no voice for the language. */
    val voiceOk: Boolean = true,
    val wake: WakeUi? = null,
    val sounds: SoundUi? = null,
    /** Tonight's bedtime plan (H10 evening, H13 bedtime) and the nights it had. */
    val bed: BedPlan? = null,
    val bedNights: Int = 0,
    /** This phone: Android version, exact alarms allowed, the alarm screen allowed over the lock screen, Live Updates allowed. */
    val sdk: Int = 0,
    val exact: Boolean = true,
    val fullScreen: Boolean = true,
    val promote: Boolean = true,
)

sealed interface PingCmd {
    data object Refresh : PingCmd
    /** H15: arm the window (end and length from the settings), stop it, the alarm screen's Stop and Snooze. */
    data object WakeArm : PingCmd
    data object WakeOff : PingCmd
    data object WakeSnooze : PingCmd
    /** H16 */
    data object SoundsStart : PingCmd
    data object SoundsStop : PingCmd
    /** Show a sample now (the brief or the nudge) so the wearer sees what arrives. */
    data class TryBrief(val morning: Boolean) : PingCmd
    /** H9: speak a sample line now. */
    data object TryVoice : PingCmd
    /** Open Android's page for exact alarms / the full-screen alarm / Live Updates. */
    data class Allow(val what: String) : PingCmd
}

/** Notification taps that open the app on a screen. */
object PingActions {
    const val TODAY = "app.small.airlive.action.PING_TODAY"
    const val DEBT = "app.small.airlive.action.PING_DEBT"
    const val NIGHT = "app.small.airlive.action.PING_NIGHT"
}

/** The pings on the phone: the coach, the reminders, the wake window and the sleep sounds, fed each second. */
object Pings : OutPart {
    private var app: Context? = null
    private var coach: Coach? = null
    private var coachCfg: CoachCfg? = null
    private var reminders: Reminders? = null
    private var remindCfg: Pair<Boolean, Boolean>? = null
    private var wake: WakeDetector? = null
    private var fade: SleepFade? = null
    private var lastIns: Ins? = null
    private var lastPrefs: Map<String, String> = emptyMap()

    /** True while sleep sounds play (the record service adds the media playback type). */
    val playing: Boolean get() = Out.state.ping.sounds != null

    override fun init(app: Context) {
        this.app = app
        PingDroid.init(app)
        lastPrefs = Out.state.prefs
        Out.set { it.copy(ping = it.ping.copy(wake = armedWake(it.prefs), sdk = PingDroid.sdk, exact = PingDroid.canExact(app),
            fullScreen = PingDroid.canFullScreen(app), promote = PingDroid.canPromote(app))) }
        PingDroid.armDaily(app, Out.state.prefs, null)
    }

    /** The armed window from its kept end (null when it is past). */
    private fun armedWake(p: Map<String, String>): WakeUi? {
        val end = p[PingKeys.H15_ARMED]?.toLongOrNull() ?: return null
        if (end + 60 * 60_000L < System.currentTimeMillis()) return null
        val len = PingKeys.int(p, PingKeys.H15_LEN, PingKeys.LEN_DEFAULT)
        return WakeUi(end - len * 60_000L, end)
    }

    override fun onSecond(now: Long, s: UiState) {
        val ctx = app ?: return
        val p = s.out.prefs
        val fresh = if (s.connected && s.bpm != null && s.hrStaleS < 3) s.bpm else null
        // H9 the voice coach, only during a recording
        if (s.recording && PingKeys.flag(p, PingKeys.H9, false)) {
            val cfg = CoachCfg(PingKeys.flag(p, PingKeys.H9_ZONE, true), PingKeys.flag(p, PingKeys.H9_SPLITS, true), PingKeys.int(p, PingKeys.H9_PACE, 5))
            if (coach == null || cfg != coachCfg) { coach = Coach(cfg); coachCfg = cfg }
            val st = s.trackStats
            val z = fresh?.let { b -> s.zones?.zoneOf(b) }
            coach?.feed(CoachIn(now, s.recordS, fresh, z, st?.splits.orEmpty(), st?.distanceM, st?.movingS))?.let { line ->
                if (PingKeys.flag(p, PingKeys.H9_DND, false) || !PingDroid.dnd(ctx)) {
                    PingDroid.say(ctx, line)
                    Out.set { it.copy(ping = it.ping.copy(lastCall = line, lastCallAt = now)) }
                }
            }
        } else if (coach != null) { coach = null; coachCfg = null }
        // H13 reminders while the band is linked
        val charge = PingKeys.flag(p, PingKeys.H13_CHARGE, false)
        val wrist = PingKeys.flag(p, PingKeys.H13_WRIST, false)
        if (charge || wrist) {
            if (reminders == null || remindCfg != (charge to wrist)) { reminders = Reminders(charge, wrist); remindCfg = charge to wrist }
            val bed = s.out.ping.bed
            reminders?.feed(RemindIn(now, ZoneId.systemDefault(), s.connected, s.contact, s.hrStaleS, s.batteryPct, bed?.bedMin ?: AlertSleep.BED_DEFAULT, bed?.wakeMin ?: AlertSleep.WAKE_DEFAULT)) // round 7 C-164: one default window
                ?.forEach { PingDroid.remind(ctx, it) }
        }
        // H10 / H13: tonight's plan whenever the insights change (and the bedtime alarm with it)
        val ins = s.insight
        if (ins !== lastIns && ins != null) {
            lastIns = ins
            // round 5 C-61 / C-114: the app's day (by the day's end); tonight's one plan
            val zone = ZoneId.systemDefault()
            val today = DayClock.today(java.time.Clock.system(zone))
            val ns = Brief.planNights(ins.year, today, s.out.tags.tags.keys) // 6.0 C-76: the board's usual nights
            val plan = Brief.tonight(s, today, System.currentTimeMillis(), zone)
            Out.set { it.copy(ping = it.ping.copy(bed = plan, bedNights = ns.size)) }
            PingDroid.armDaily(ctx, p, plan)
        }
        if (p !== lastPrefs) {
            val changed = listOf(PingKeys.H10_AM, PingKeys.H10_AM_AT, PingKeys.H10_PM, PingKeys.H10_PM_AT, PingKeys.H13_BED).any { p[it] != lastPrefs[it] }
            lastPrefs = p
            if (changed) PingDroid.armDaily(ctx, p, s.out.ping.bed)
        }
        // H15 the wake window: the detector runs from arming to the end
        val w = s.out.ping.wake
        if (w != null && w.ringing == null) {
            // the detector looks for one light moment; after it rang (and a snooze) only the alarm clock rings again
            if (w.lightAt == null && w.snoozeTo == null) {
                // the detector from arming (its settled level needs the beats before the window); 5.1.3: the accelerometer only
                // from a minute before the window opens (WakePlan.motionNow), not all night
                if (wake == null) wake = WakeDetector(w.startAt, w.endAt, AsleepTest.bandRest(s))
                if (WakePlan.motionNow(now, w.startAt, w.endAt)) PingDroid.motion(ctx, true)
                val d = wake!!
                if (fresh != null) d.beat(now, fresh)
                d.check(now)?.let { t -> ring(WakeWhy.LIGHT, t) }
                if (d.base != w.base) Out.set { it.copy(ping = it.ping.copy(wake = it.ping.wake?.copy(base = d.base))) }
            }
            // the alarm clock should have fired a minute ago (a phone that held it back): ring now
            val due = w.snoozeTo ?: w.endAt
            if (now >= due + 60_000L) ring(if (w.snoozeTo != null) WakeWhy.SNOOZE else WakeWhy.END, now)
        }
        // H16 the sleep sounds' fade
        val so = s.out.ping.sounds
        val f = fade
        if (so != null && f != null) {
            if (fresh != null) f.beat(now, fresh)
            f.tick(now)
            val v = f.volume(now)
            PingDroid.volume(v)
            if (f.over(now)) stopSounds()
            else if (v != so.volume || f.fadeAt != so.fadeAt) Out.set { it.copy(ping = it.ping.copy(sounds = it.ping.sounds?.copy(volume = v, fadeAt = f.fadeAt, settledAt = f.settledAt))) }
        }
    }

    override fun holds(s: UiState): String? {
        val pu = s.out.ping
        val words = ArrayList<String>()
        pu.wake?.let { w ->
            val z = ZoneId.systemDefault()
            words += when {
                w.ringing != null -> "Alarm"
                // 4.9 P18: a snoozed proof ring has no window
                w.startAt == w.endAt -> "Alarm snoozed"
                else -> "Wake window ${hm(w.startAt, z)}–${hm(w.endAt, z)}"
            }
        }
        if (pu.sounds != null) words += "Sleep sounds"
        return words.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    override fun cmd(c: OutCmd) {
        val ctx = app ?: return
        if (c !is OutCmd.Ping) return
        when (val p = c.c) {
            PingCmd.Refresh -> Out.set { it.copy(ping = it.ping.copy(exact = PingDroid.canExact(ctx), fullScreen = PingDroid.canFullScreen(ctx), promote = PingDroid.canPromote(ctx))) }
            PingCmd.WakeArm -> armWake(ctx)
            PingCmd.WakeOff -> wakeOff(ctx)
            PingCmd.WakeSnooze -> snooze(ctx)
            PingCmd.SoundsStart -> startSounds(ctx)
            PingCmd.SoundsStop -> stopSounds()
            is PingCmd.TryBrief -> PingDroid.brief(ctx, p.morning, Out.ui())
            PingCmd.TryVoice -> PingDroid.say(ctx, Coach.zoneLine(2, 128) + ". " + Coach.splitLine(Split(1, 341, 142)))
            is PingCmd.Allow -> PingDroid.allow(ctx, p.what)
        }
    }

    override fun stopHolds() {
        stopSounds()
        app?.let { wakeOff(it) }
    }

    override fun open(app: Context, action: String?, data: Uri?): Boolean {
        val (tab, id) = when (action) {
            PingActions.TODAY -> 0 to null
            PingActions.DEBT -> 3 to "debt"
            PingActions.NIGHT -> 3 to "night" // round 5 C-124: Last night over SLEEP (its tab), never over MOVE
            else -> return false
        }
        Engine.get(app).goScreen(tab, id)
        return true
    }

    // ---------------------------------------------------------------- H15

    private fun armWake(ctx: Context) {
        val p = Out.state.prefs
        if (!PingDroid.canExact(ctx)) {
            Out.set { it.copy(ping = it.ping.copy(exact = false)) }
            PingDroid.allow(ctx, "exact")
            return
        }
        val (start, end) = WakePlan.window(System.currentTimeMillis(), PingKeys.int(p, PingKeys.H15_END, PingKeys.END_DEFAULT),
            PingKeys.int(p, PingKeys.H15_LEN, PingKeys.LEN_DEFAULT), ZoneId.systemDefault())
        Out.setPref(PingKeys.H15_ARMED, end.toString())
        wake = null
        PingDroid.armWake(ctx, start, end)
        Out.set { it.copy(ping = it.ping.copy(exact = true, wake = WakeUi(start, end))) }
        try { Engine.get(ctx).linkNow(user = true) } catch (_: Exception) {}
        Out.recheck()
    }

    /** The alarm rings now: a light moment, the window's end or the end of a snooze. */
    fun ring(why: WakeWhy, at: Long) {
        val ctx = app ?: return
        val w = Out.state.ping.wake ?: return
        if (w.ringing != null) return
        Out.set { it.copy(ping = it.ping.copy(wake = w.copy(ringing = why, lightAt = if (why == WakeWhy.LIGHT) at else w.lightAt, snoozeTo = null))) }
        PingDroid.motion(ctx, false)
        // 4.9 P16: this ring's wake mission (before the notification, which leaves Stop out while the mission runs)
        BedsideAlarm.ringing(ctx, why, at)
        PingDroid.ring(ctx, why, at)
        Out.recheck()
    }

    /** 4.9 P18: the wake proof rings the alarm again after a stop (no window is armed any more: a window of one moment). */
    fun proofRing(at: Long) {
        val ctx = app ?: return
        if (Out.state.ping.wake?.ringing != null) return
        Out.set { it.copy(ping = it.ping.copy(wake = WakeUi(at, at, ringing = WakeWhy.PROOF))) }
        BedsideAlarm.ringing(ctx, WakeWhy.PROOF, at)
        PingDroid.ring(ctx, WakeWhy.PROOF, at)
        Out.recheck()
    }

    private fun snooze(ctx: Context) {
        val w = Out.state.ping.wake ?: return
        val to = System.currentTimeMillis() + 9 * 60_000L
        PingDroid.silence(ctx)
        PingDroid.snoozeTo(ctx, to)
        Out.set { it.copy(ping = it.ping.copy(wake = w.copy(ringing = null, snoozeTo = to))) }
        // 4.9 P16: the mission comes back with the next ring
        BedsideAlarm.snoozed()
    }

    private fun wakeOff(ctx: Context) {
        if (Out.state.ping.wake == null && Out.pref(PingKeys.H15_ARMED) == null) return
        val ringing = Out.state.ping.wake?.ringing != null
        val now = System.currentTimeMillis()
        // 4.9 P16: while a wake mission runs, Stop waits for it (a plain Stop comes back after 10 minutes of ringing)
        if (ringing && !BedsideAlarm.stopAllowed(now)) return
        PingDroid.silence(ctx)
        PingDroid.disarmWake(ctx)
        PingDroid.motion(ctx, false)
        wake = null
        Out.setPref(PingKeys.H15_ARMED, null)
        Out.set { it.copy(ping = it.ping.copy(wake = null)) }
        // 4.9 P16 / P18: log the mission, and after a ring the wake proof may watch
        BedsideAlarm.stopped(ctx, now, ringing)
        Out.recheck()
    }

    /** The phone moved (the wake window's motion listener; 4.9 P18's wake proof listens too). */
    fun moved(t: Long) { wake?.moved(t); BedsideAlarm.moved(t) }

    // ---------------------------------------------------------------- H16

    private fun startSounds(ctx: Context) {
        val p = Out.state.prefs
        val kind = SleepSound.entries.firstOrNull { it.name == p[PingKeys.H16_KIND] } ?: SleepSound.RAIN
        val timer = p[PingKeys.H16_MODE]?.toIntOrNull()?.takeIf { it in PingKeys.TIMERS }
        val level = AsleepTest.bandRest(Out.ui())
        val now = System.currentTimeMillis()
        fade = SleepFade(now, timer, level)
        Out.set { it.copy(ping = it.ping.copy(sounds = SoundUi(kind, now, timer, level))) }
        PingDroid.play(ctx, kind)
        try { Engine.get(ctx).linkNow(user = true) } catch (_: Exception) {}
        Out.recheck()
        PingDroid.refreshService(ctx) // the record service takes the media playback type while the sounds play
    }

    private fun stopSounds() {
        fade = null
        PingDroid.stopPlay()
        if (Out.state.ping.sounds != null) Out.set { it.copy(ping = it.ping.copy(sounds = null)) }
        Out.recheck()
    }

    private fun hm(t: Long, zone: ZoneId): String { val z = Instant.ofEpochMilli(t).atZone(zone); return String.format(Locale.US, "%02d:%02d", z.hour, z.minute) }
}
