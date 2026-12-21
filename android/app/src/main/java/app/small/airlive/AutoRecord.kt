package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 5.1.2 "Auto record" (user ask, 14 Dec 2026, a screenshot of the Activity tab and "Auto record"): Air Live records
 * the day by itself with Air Live closed, and the Activity tab shows what it recorded or, when it recorded nothing,
 * exactly why, with one tap to fix it. The rules here are pure (JVM tests: AutoRecordTest); the phone side is
 * AutoRecordAndroid.kt, the screens RedlineActivity.kt and ClearAutoRec.kt.
 *  A  Phone steps: the phone's step counter is read with Air Live closed too (a 15-minute job, the still fixes, the
 *     activity changes, a restart) and kept; a day's steps = the band's, then the phone's after the band's newest synced
 *     steps (never both for the same minutes); a day with no band steps = the phone's, marked phone.
 *  B  The last 7 days ending today, against the 7 days before.
 *  C  The AUTO RECORD block, the recording health log and "Why didn't it record?", a walk the step counter saw starting
 *     the day's trail when Play services stays silent, and the phone maker's auto-start page.
 */

// ---------------------------------------------------------------- A: the phone's steps

/** The phone's own steps in a span; [about] = part of it is an even-pace share of two readings far apart. */
data class PhoneSpan(val steps: Int, val about: Boolean)

object PhoneCount {
    /** Two readings in a row: the phone restarted between them (a lower count, or another boot number). */
    fun restarted(a: CounterSample, b: CounterSample): Boolean =
        b.count < a.count || (a.boot != null && b.boot != null && a.boot != b.boot)

    /** Steps between two readings in a row; after a restart the counter starts from 0, so [b]'s count is all new. */
    fun inc(a: CounterSample, b: CounterSample): Long = if (restarted(a, b)) b.count else b.count - a.count

    /**
     * The phone's steps between [from] and [to] (epoch ms). A pair of readings that straddles either end gives its share by
     * time (an even pace); when those two are more than [PhoneSteps.NEAR_MS] apart the span is [PhoneSpan.about]. Null when
     * no pair of readings overlaps the span (the phone was not read then).
     */
    fun between(samples: List<CounterSample>, from: Long, to: Long): PhoneSpan? {
        if (to <= from) return null
        val s = sorted(samples)
        var total = 0.0
        var any = false
        var about = false
        for (k in 1 until s.size) {
            val a = s[k - 1]
            val b = s[k]
            if (b.t <= a.t) continue
            val lo = max(a.t, from)
            val hi = min(b.t, to)
            if (hi <= lo) continue
            any = true
            val inc = inc(a, b).toDouble()
            if (lo == a.t && hi == b.t) total += inc
            else {
                total += inc * (hi - lo) / (b.t - a.t)
                if (inc > 0 && b.t - a.t > PhoneSteps.NEAR_MS) about = true
            }
        }
        return if (any) PhoneSpan(total.roundToInt(), about) else null
    }

    /** [samples] in time order (as they are kept: no copy then). */
    fun sorted(samples: List<CounterSample>): List<CounterSample> =
        if ((1 until samples.size).all { samples[it - 1].t <= samples[it].t }) samples else samples.sortedBy { it.t }

    /**
     * What is kept for good: the last [FULL_DAYS] days as read, older days thinned to the last reading of each 15 minutes
     * (and every reading just before a restart, so no step is lost at a restart).
     */
    const val FULL_DAYS = 2
    const val SLOT_MS = 15 * 60_000L

    fun thin(samples: List<CounterSample>, now: Long): List<CounterSample> {
        val s = samples.sortedBy { it.t }
        val cut = now - FULL_DAYS * 86_400_000L
        val out = ArrayList<CounterSample>()
        for (k in s.indices) {
            val c = s[k]
            val next = s.getOrNull(k + 1)
            val keep = c.t >= cut || next == null || next.t / SLOT_MS != c.t / SLOT_MS || restarted(c, next)
            if (keep) out += c
        }
        return out
    }
}

/** 5.1.2 A: one day's steps on the Activity tab. */
data class DaySteps(
    val date: LocalDate,
    /** The band's steps (null = none synced for that day). */
    val band: Int?,
    /** The phone's steps added after [phoneFrom] (0 = none). */
    val phone: Int = 0,
    /** Where the phone's part starts (epoch ms): just after the band's newest synced steps, or midnight on a day with no
     *  band steps. */
    val phoneFrom: Long? = null,
    /** The phone's part is partly an even-pace share (its readings around [phoneFrom] or midnight were far apart). */
    val about: Boolean = false,
) {
    /** The day's steps: the band's, then the phone's; null = neither has any. */
    val total: Int? get() = if (phone == 0) band else (band ?: 0) + phone
    /** No band steps that day: the phone's count alone ("phone"). */
    val phoneOnly: Boolean get() = (band ?: 0) == 0 && phone > 0
}

object StepsMerge {
    /**
     * [d]'s steps: the band's ([band]) for the time the band has synced; after the band's newest steps record ([bandNewest],
     * epoch ms) the phone's count fills in; never both for the same minutes. A day with no band steps is the phone's
     * from midnight. Up to [now] only. A past day the band has steps for takes the phone's steps only after the band's
     * newest record, while that record still lies inside the day (the band stopped counting that evening); once the band
     * has synced past the day it is the band's alone here, and the store keeps the band-then-phone total (round 8 P-124,
     * Archive.keepMerged).
     */
    /** 6.0 C-70: a day's span by the day you lived (DayClock), as the band's totals are cut; midnight to midnight by default. */
    fun bounds(d: LocalDate, zone: ZoneId): Pair<Long, Long> = DayClock.startMs(d, zone) to DayClock.startMs(d.plusDays(1), zone)

    fun day(d: LocalDate, band: Int?, bandNewest: Long?, samples: List<CounterSample>, zone: ZoneId, now: Long): DaySteps {
        val (s, end) = bounds(d, zone)
        val e = min(end, now)
        if (e <= s) return DaySteps(d, band)
        val from = when {
            (band ?: 0) == 0 -> s
            bandNewest == null || bandNewest >= e -> return DaySteps(d, band)
            else -> max(s, bandNewest)
        }
        val p = PhoneCount.between(samples, from, e) ?: return DaySteps(d, band)
        if (p.steps <= 0) return DaySteps(d, band)
        return DaySteps(d, band, p.steps, from, p.about)
    }

    /**
     * The last [n] days ending [today] (the Activity tab's 7 and the 7 before them): [year] the band's days, [todayBand]
     * the band's steps today so far, [bandNewest] the end of its newest steps record. Band numbers read before midnight
     * (the newest record before today) are yesterday's: today is then the phone's from midnight until the band reads again.
     */
    fun window(
        year: List<DayRec>, todayBand: Int?, bandNewest: Long?, samples: List<CounterSample>, today: LocalDate, zone: ZoneId,
        now: Long, n: Int = 14,
    ): Map<LocalDate, DaySteps> {
        val by = year.associateBy { it.date }
        val s = PhoneCount.sorted(samples)
        val fresh = bandNewest != null && bandNewest >= bounds(today, zone).first
        return (n - 1 downTo 0).map { today.minusDays(it.toLong()) }.associateWith { d ->
            if (d == today) day(d, if (fresh) todayBand ?: by[d]?.steps else null, bandNewest.takeIf { fresh }, s, zone, now)
            else day(d, by[d]?.steps, bandNewest, s, zone, now)
        }
    }
}

// ---------------------------------------------------------------- C: the recording health log

/** What the log notes (no place in any of them). */
enum class RecEv {
    /** Play services reported activity changes ([RecEvent.what] = the kinds, "WALK;STILL"). */
    DOING,
    /** A start was tried ([RecEvent.what] = "trail" or "record"). */
    TRY,
    STARTED,
    /** Android refused the start ([RecEvent.what] = "trail:<exception>", "record:<exception>", or "gps:<exception>": the
     *  recording went on without GPS). */
    REFUSED,
    /** GPS fixes kept by the trail ([RecEvent.n]) in the hour before [RecEvent.t]. */
    FIXES,
    /** A still fix arrived (the 15-minute place fix while still). */
    STILL,
    /** The step counter was read; [RecEvent.n] = steps since the reading before ([RecEvent.what] = "who/minutes since it":
     *  "job/15", "still/14", "boot/300"). */
    STEPS,
    /** The phone's state changed: "always=1;unres=0;restricted=0;bucket=10;saver=0;loc=1". */
    STATE,
    /** The step counter saw a walk with no trail running: the trail was started from it ([RecEvent.n] = steps). */
    TRIGGER,
    /** The phone restarted. */
    BOOT,
    /** A check ran ([RecEvent.what] = who ran it, "job" the 15-minute one; ":noperm" / ":nosensor" / ":noread" = no reading). */
    CHECK,
}

data class RecEvent(val t: Long, val ev: RecEv, val what: String = "", val n: Int = 0) {
    fun line(): String = "$t,${ev.name},${what.replace(',', ';').replace('\n', ' ')},$n"

    /** STATE's fields ("always" -> "1"). */
    fun fields(): Map<String, String> = what.split(';').mapNotNull { f -> f.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()

    companion object {
        fun parse(line: String): RecEvent? {
            val p = line.trim().split(',')
            if (p.size < 4) return null
            val t = p[0].toLongOrNull() ?: return null
            val ev = runCatching { RecEv.valueOf(p[1]) }.getOrNull() ?: return null
            return RecEvent(t, ev, p[2], p[3].toIntOrNull() ?: 0)
        }
    }
}

/** The phone's state the log keeps (on change) and the block reads. */
data class RecFacts(
    /** Location "Allow all the time" (or Android 9 and older). */
    val always: Boolean = true,
    /** Battery use not optimized ("Unrestricted"): Android 12+ lets the app start recording from the background. */
    val unrestricted: Boolean = true,
    /** Battery use set to Restricted. */
    val restricted: Boolean = false,
    /** Android's app standby bucket (10 active ... 40 rare, 45 restricted); null = not known. */
    val bucket: Int? = null,
    val saver: Boolean = false,
    val locationOn: Boolean = true,
    /** The phone's maker is one that stops background apps, and its auto-start page has not been opened from Air Live. */
    val autoStart: Boolean = false,
    /** The maker's auto-start page is known (Settings > Permissions keeps the line). */
    val makerPage: Boolean = false,
    /** Physical activity allowed (the step counter can be read). */
    val activity: Boolean = true,
    /** The phone has a step counter. */
    val stepSensor: Boolean = true,
) {
    fun line(): String = "always=${b(always)};unres=${b(unrestricted)};restricted=${b(restricted)};bucket=${bucket ?: ""};saver=${b(saver)};loc=${b(locationOn)};act=${b(activity)};sensor=${b(stepSensor)}"

    private fun b(x: Boolean) = if (x) "1" else "0"

    companion object {
        const val RARE = 40
        fun of(e: RecEvent): RecFacts {
            val f = e.fields()
            fun on(k: String, d: Boolean) = f[k]?.let { it == "1" } ?: d
            return RecFacts(
                on("always", true), on("unres", true), on("restricted", false), f["bucket"]?.toIntOrNull(), on("saver", false), on("loc", true),
                activity = on("act", true), stepSensor = on("sensor", true),
            )
        }
    }
}

object RecLog {
    const val KEEP_DAYS = 14

    fun prune(all: List<RecEvent>, now: Long): List<RecEvent> = all.filter { it.t >= now - KEEP_DAYS * 86_400_000L }.sortedBy { it.t }
}

/** What fixes a reason (one tap). */
enum class RecFix { ALLOW_ALWAYS, UNRESTRICTED, AUTO_START, SAVER_OFF, LOCATION_ON, OPEN_APP, ALLOW_ACTIVITY }

/** One plain line of "Why didn't it record?" and its fix. */
data class Why(val line: String, val fix: RecFix? = null)

object RecWhy {
    /** A rise of this many steps between two readings, with no walk reported near it, is a walk Play services missed. */
    const val MISSED_STEPS = 150

    private fun hm(t: Long, zone: ZoneId) = Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime())

    /** The state in force at [t]: the newest STATE at or before it (else the first one after, else defaults). */
    private fun factsAt(ev: List<RecEvent>, t: Long): RecFacts? =
        (ev.lastOrNull { it.ev == RecEv.STATE && it.t <= t } ?: ev.firstOrNull { it.ev == RecEv.STATE })?.let(RecFacts::of)

    /** Why Android refused a start, from the state then. */
    private fun refusedWhy(f: RecFacts?, ex: String): Pair<String, RecFix?> = when {
        f?.saver == true -> "battery saver was on" to RecFix.SAVER_OFF
        f?.restricted == true -> "Air Live's battery use was Restricted" to RecFix.UNRESTRICTED
        f?.always == false -> "Location was not allowed all the time" to RecFix.ALLOW_ALWAYS
        f?.unrestricted == false -> "battery use was optimized, so Android does not let it start from the background" to RecFix.UNRESTRICTED
        f?.locationOn == false -> "the phone's location was off" to RecFix.LOCATION_ON
        ex.isNotBlank() -> "Android said $ex" to null
        else -> "Android gave no reason" to null
    }

    /**
     * The plain reasons for [day], newest facts last: refused starts (with the state then), Play services' silence, steps
     * with no walk reported (and the trail started from them), the 15-minute check not running, battery saver spells, and
     * what stops it now ([now]: the current state). [recorded] = routes kept today (started by themselves).
     */
    fun of(all: List<RecEvent>, day: LocalDate, zone: ZoneId, now: Long, recorded: Int, current: RecFacts, trailOn: Boolean): List<Why> {
        val (s, e) = TrailRanges.bounds(day, zone)
        val ev = all.filter { it.t in s until e }.sortedBy { it.t }
        val out = ArrayList<Why>()
        // refused starts
        for (r in ev.filter { it.ev == RecEv.REFUSED }) {
            val what = r.what.substringBefore(':')
            val ex = r.what.substringAfter(':', "")
            // 5.1.3: not Android: Air Live's own heat and battery guards held the trail back
            if (ex.startsWith("rest:")) {
                val g = ex.substringAfter("rest:").replace('_', ' ')
                out += Why("Air Live held the trail back at ${hm(r.t, zone)}: ${if (g == "hot") "the phone was hot" else g}, so the battery lasts.")
                continue
            }
            val (why, fix) = refusedWhy(factsAt(all, r.t), ex)
            val thing = when (what) { "record" -> "start the recording"; "gps" -> "give the recording GPS"; else -> "start the trail" }
            out += Why("Android refused to $thing at ${hm(r.t, zone)}: $why.", fix)
        }
        // Play services
        val doing = ev.filter { it.ev == RecEv.DOING }
        val walks = doing.filter { d -> d.what.split(';').any { it == Doing.WALK.name || it == Doing.RUN.name || it == Doing.BIKE.name } }
        if (doing.isEmpty()) out += Why("Play services reported no activity change today, so nothing told Air Live you were walking.")
        else if (walks.isEmpty()) out += Why("Play services reported no walk, run or ride today (only still or in a vehicle).")
        // steps with no walk reported near them
        for (st in ev.filter { it.ev == RecEv.STEPS && it.n >= MISSED_STEPS }) {
            // over at most 30 minutes, at a walk's pace or more (a night's steps read at once in the morning are not a walk)
            val mins = st.what.substringAfter('/', "").toIntOrNull() ?: continue
            if (mins !in 1..30 || st.n.toDouble() / mins < WalkTrigger.MIN_RATE) continue
            val near = walks.any { kotlin.math.abs(it.t - st.t) <= 20 * 60_000L }
            if (!near) out += Why("The phone counted ${Fmt.count(st.n.toLong())} steps by ${hm(st.t, zone)}, but Play services reported no walk then.")
        }
        for (tr in ev.filter { it.ev == RecEv.TRIGGER }) {
            val ok = ev.any { it.ev == RecEv.STARTED && it.what == "trail" && it.t in tr.t..tr.t + 120_000L }
            out += Why("Air Live ${if (ok) "started" else "tried to start"} the trail itself at ${hm(tr.t, zone)} from the step count (${Fmt.count(tr.n.toLong())} steps).")
        }
        // a trail started that never got a fix
        for (st in ev.filter { it.ev == RecEv.STARTED && it.what == "trail" }) {
            val fixes = ev.filter { it.ev == RecEv.FIXES && it.t >= st.t && it.t <= st.t + 3 * 3_600_000L }
            if (fixes.isNotEmpty() && fixes.all { it.n == 0 }) out += Why("The trail started at ${hm(st.t, zone)} but got no GPS fix (indoors, or location held back).", RecFix.LOCATION_ON)
        }
        // the 15-minute check (it runs without a reading too: no step counter, or Physical activity not allowed)
        val checks = ev.filter { it.ev == RecEv.CHECK && it.what.substringBefore(':') == "job" }
        if (!current.activity) out += Why("Physical activity is not allowed, so Air Live cannot read the phone's steps or see a walk with Air Live closed.", RecFix.ALLOW_ACTIVITY)
        else if (!current.stepSensor) out += Why("This phone has no step counter, so only Play services can tell Air Live you started walking.")
        if (checks.isEmpty() && now - s > 2 * 3_600_000L) {
            out += Why(
                "Air Live's 15-minute check has not run today: the phone is stopping it in the background.",
                if (current.autoStart) RecFix.AUTO_START else RecFix.UNRESTRICTED,
            )
        }
        // battery saver spells
        var since: Long? = null
        // the state in force at midnight; none logged before it = not known, so no spell is said to start at midnight
        var was = all.lastOrNull { it.ev == RecEv.STATE && it.t <= s }?.let { RecFacts.of(it).saver } == true
        if (was) since = s
        for (x in ev.filter { it.ev == RecEv.STATE }) {
            val on = RecFacts.of(x).saver
            if (on && !was) since = x.t
            if (!on && was) { out += Why("Battery saver was on from ${hm(since ?: s, zone)} to ${hm(x.t, zone)}: Android holds back GPS and background starts then."); since = null }
            was = on
        }
        if (was) out += Why("Battery saver has been on since ${hm(since ?: s, zone)}: Android holds back GPS and background starts while it is on.", RecFix.SAVER_OFF)
        // what stops it now
        if (!current.always) out += Why("Location is not set to “Allow all the time”, so nothing starts with Air Live closed.", RecFix.ALLOW_ALWAYS)
        if (!current.locationOn) out += Why("The phone's location is off.", RecFix.LOCATION_ON)
        if (current.restricted) out += Why("Air Live's battery use is set to Restricted, so Android stops it in the background.", RecFix.UNRESTRICTED)
        else if (!current.unrestricted) out += Why("Battery use is optimized: Android may refuse to start a recording from the background.", RecFix.UNRESTRICTED)
        if ((current.bucket ?: 0) >= RecFacts.RARE) out += Why("Android has put Air Live among rarely used apps, so its background checks run only a few times a day. Opening Air Live moves it back.", RecFix.OPEN_APP)
        if (current.autoStart) out += Why("Your phone's maker stops background apps unless auto-start is allowed for Air Live.", RecFix.AUTO_START)
        if (!trailOn) out += Why("Trails are off, so no day trail is kept (Record by itself still records walks).")
        if (out.isEmpty()) out += Why(if (recorded > 0) "Nothing went wrong today." else "Nothing in the log explains it: no walk, run or ride was seen today.")
        return out.distinctBy { it.line }
    }
}

// ---------------------------------------------------------------- C: a walk the step counter saw

object WalkTrigger {
    const val MIN_STEPS = 150
    /** Steps a minute, on average between the two readings (a slow walk is about 80). */
    const val MIN_RATE = 10.0
    const val MIN_GAP_MS = 5 * 60_000L
    const val MAX_GAP_MS = 30 * 60_000L
    /** One start at most this often. */
    const val AGAIN_MS = 15 * 60_000L

    /**
     * The newest reading [cur] against the newest one 5 to 30 minutes before it: 150 steps or more at 10 a minute or more =
     * walking now (the day's trail starts from it). Returns the steps, or null = not walking (or started too recently).
     */
    fun walking(samples: List<CounterSample>, cur: CounterSample, lastTrigger: Long?): Int? {
        if (lastTrigger != null && cur.t - lastTrigger < AGAIN_MS) return null
        val a = samples.filter { cur.t - it.t in MIN_GAP_MS..MAX_GAP_MS }.maxByOrNull { it.t } ?: return null
        val rise = PhoneCount.inc(a, cur)
        val mins = (cur.t - a.t) / 60_000.0
        return rise.toInt().takeIf { rise >= MIN_STEPS && rise / mins >= MIN_RATE }
    }
}

// ---------------------------------------------------------------- C: the phone maker's auto-start page

object AutoStart {
    /** An activity of the maker's own settings app ([pkg] / [cls]). */
    data class Target(val pkg: String, val cls: String)

    private val XIAOMI = listOf(Target("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
    private val OPPO = listOf(
        Target("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        Target("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
        Target("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
        Target("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
    )
    private val VIVO = listOf(
        Target("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        Target("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
        Target("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
    )
    private val HUAWEI = listOf(
        Target("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        Target("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
    )
    private val HONOR = listOf(Target("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")) + HUAWEI
    private val ONEPLUS = listOf(Target("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")) + OPPO
    private val ASUS = listOf(Target("com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"))
    private val LETV = listOf(Target("com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"))

    /** The known pages for the maker ([maker] = Build.MANUFACTURER, any case), the most likely first; empty = none known. */
    fun targets(maker: String): List<Target> = when (maker.trim().lowercase()) {
        "xiaomi", "redmi", "poco" -> XIAOMI
        "oppo", "realme" -> OPPO
        "vivo", "iqoo" -> VIVO
        "huawei" -> HUAWEI
        "honor" -> HONOR
        "oneplus" -> ONEPLUS
        "asus" -> ASUS
        "letv", "leeco" -> LETV
        else -> emptyList()
    }
}

// ---------------------------------------------------------------- C: the AUTO RECORD block

enum class ArState { RECORDING, WAITING, OFF, BLOCKED }

/** The block's state; BLOCKED carries the reason and its one fix ([perm]: through Setup; [fix]: a system page). */
data class ArBlock(val state: ArState, val reason: String? = null, val perm: Perm? = null, val fix: RecFix? = null)

object AutoRecBlock {
    fun of(
        on: Boolean, recording: Boolean, playServices: Boolean, missing: Perm?, facts: RecFacts, lowBattery: Boolean,
        rest: String? = null, hot: Boolean = false,
    ): ArBlock = when {
        recording -> ArBlock(ArState.RECORDING)
        !on -> ArBlock(ArState.OFF)
        !playServices -> ArBlock(ArState.BLOCKED, "Google Play services' activity recognition is missing on this phone, so nothing tells Air Live you started walking.")
        missing != null -> ArBlock(ArState.BLOCKED, PermNeeds.line(missing) + " to record with Air Live closed.", perm = missing)
        !facts.locationOn -> ArBlock(ArState.BLOCKED, "The phone's location is off.", fix = RecFix.LOCATION_ON)
        // 5.1.3: the heat and battery guards (Heat.kt)
        hot -> ArBlock(ArState.BLOCKED, "Paused while the phone is hot. It starts again once the phone cools; a recording you start still records, with GPS at its lowest.")
        rest != null -> ArBlock(ArState.BLOCKED, "Paused for today: ${rest}. It starts again tomorrow, so the battery lasts the day; a recording you start still records.")
        facts.restricted -> ArBlock(ArState.BLOCKED, "Air Live's battery use is set to Restricted, so Android stops it in the background.", fix = RecFix.UNRESTRICTED)
        facts.saver -> ArBlock(ArState.BLOCKED, "Battery saver is on: Android holds back GPS and background starts while it is on.", fix = RecFix.SAVER_OFF)
        lowBattery -> ArBlock(ArState.BLOCKED, "Battery under ${AutoRecRule.LOW_BATTERY} % and not charging: it starts again once charging or above ${AutoRecRule.LOW_BATTERY} %.")
        else -> ArBlock(ArState.WAITING)
    }

    /** The one warning under WAITING that makes a start from the background less likely (null = none). */
    fun warn(f: RecFacts): Why? = when {
        !f.unrestricted -> Why("Battery use is optimized: allow it unrestricted so Android lets Air Live start recording from the background.", RecFix.UNRESTRICTED)
        f.autoStart -> Why("Allow auto-start for Air Live in your phone's settings, or the phone may stop it in the background.", RecFix.AUTO_START)
        else -> null
    }
}

/** The block's and the steps board's words (plain English; translated at run time by T()). */
object ArWords {
    fun state(st: ArState): String = when (st) {
        ArState.RECORDING -> "Recording now"
        ArState.WAITING -> "On, waiting for a walk"
        ArState.OFF -> "Off"
        ArState.BLOCKED -> "Blocked"
    }

    /** The fix's button word (null = nothing to tap: opening Air Live already moves it back). */
    fun fix(f: RecFix): String? = when (f) {
        RecFix.ALLOW_ALWAYS -> "Allow all the time"
        RecFix.UNRESTRICTED -> "Allow unrestricted battery"
        RecFix.AUTO_START -> "Allow auto-start"
        RecFix.SAVER_OFF -> "Open battery saver"
        RecFix.LOCATION_ON -> "Turn on location"
        RecFix.ALLOW_ACTIVITY -> "Allow Physical activity"
        RecFix.OPEN_APP -> null
    }

    private fun hm(t: Long, zone: ZoneId) = Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime())

    /** Under the big number: what the phone added ("+1,240 phone steps since the band's 13:05 sync"); null = nothing. */
    fun phone(d: DaySteps, zone: ZoneId): String? {
        if (d.phone <= 0) return null
        val n = (if (d.about) "about " else "") + Fmt.count(d.phone)
        val from = d.phoneFrom
        return when {
            d.phoneOnly -> "$n steps counted by the phone: no band steps that day"
            from == null -> "+$n phone steps"
            else -> "+$n phone steps since the band's ${hm(from, zone)} sync"
        }
    }

    /** "Band last synced 13:05" / "Band last synced Sun 21:40" / none today. */
    fun synced(newest: Long?, today: LocalDate, zone: ZoneId): String {
        if (newest == null) return "No band steps synced yet today"
        val z = Instant.ofEpochMilli(newest).atZone(zone)
        return "Band last synced " + (if (z.toLocalDate() == today) "" else Fmt.weekday(z.toLocalDate()) + " ") + Fmt.clock(z.toLocalTime())
    }

    /** The day trail's line on the block. */
    fun trail(on: Boolean, running: Boolean, km: Double?): String = when {
        !on -> "Day trail: off"
        // 6.0 C-71: the day trail's km are on foot and by bike (a drive is apart), and say so
        running -> "Day trail: recording now" + (km?.let { ", ${Fmt.num(it, 1)} km on foot and by bike today" } ?: "")
        km != null && km > 0.0 -> "Day trail today: ${Fmt.num(km, 1)} km on foot and by bike"
        else -> "Day trail today: nothing yet"
    }

    /** The routes that started by themselves today ("2 routes started by themselves today"). */
    fun routes(n: Int): String = when (n) {
        0 -> "No route started by itself today"
        1 -> "1 route started by itself today"
        else -> "$n routes started by themselves today"
    }

    /** "2 under 5 min left out". */
    fun left(n: Int): String? = if (n <= 0) null else "$n under 5 min left out"
}

/** What "Why didn't it record?" counts from today's log (the plain summary above the reasons). */
data class RecDay(val changes: Int, val walks: Int, val tried: Int, val started: Int, val refused: Int, val checks: Int, val lastCheck: Long?, val fixes: Int, val triggers: Int) {
    companion object {
        fun of(log: List<RecEvent>, day: LocalDate, zone: ZoneId): RecDay {
            val (s, e) = TrailRanges.bounds(day, zone)
            val ev = log.filter { it.t in s until e }
            val doing = ev.filter { it.ev == RecEv.DOING }
            val checks = ev.filter { it.ev == RecEv.CHECK && it.what.substringBefore(':') == "job" }
            return RecDay(
                doing.sumOf { d -> d.what.split(';').count { it.isNotBlank() } },
                doing.sumOf { d -> d.what.split(';').count { it == Doing.WALK.name || it == Doing.RUN.name || it == Doing.BIKE.name } },
                ev.count { it.ev == RecEv.TRY }, ev.count { it.ev == RecEv.STARTED }, ev.count { it.ev == RecEv.REFUSED },
                checks.size, checks.maxOfOrNull { it.t }, ev.filter { it.ev == RecEv.FIXES }.sumOf { it.n }, ev.count { it.ev == RecEv.TRIGGER },
            )
        }
    }
}
