package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

// 4.6 Numbers you can trust, the live link (fork L): W1 accuracy audit, W13 glitch filter, Y3 gap healer,
// Y4 link lost or band off, Y6 simulated heart source.
// Pure logic here (JVM tests); the Android side in LiveGuardAndroid.kt; the screens in ClearLiveGuard.kt.

// ---------------------------------------------------------------- W13 the glitch filter

/** A live reading the filter dropped: its time, its value and the readings on either side (null = none came in time). */
data class Glitch(val t: Long, val bpm: Int, val before: Int, val after: Int?) {
    fun line(): String = "$t,$bpm,$before,${after ?: ""}"

    companion object {
        fun parse(s: String): Glitch? = try {
            val p = s.split(',')
            Glitch(p[0].toLong(), p[1].toInt(), p[2].toInt(), p.getOrNull(3)?.takeIf { it.isNotBlank() }?.toInt())
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * W13: a live reading is dropped when it differs by more than [JUMP] from the readings on both sides. In real time: a
 * reading within [JUMP] of the one before passes at once (no delay); a bigger jump is held until the next reading. If the
 * next is also more than [JUMP] away from it, the held one is dropped; if not, it was a real jump and both pass. A held
 * reading with no next within [HOLD_MS] is dropped too, as not confirmed: delivered late it would show a 3-second-old
 * value as "now". The reading before counts as a neighbour only when it came within [NEIGHBOUR_MS]; after a gap or a
 * new link the first reading passes. [reset] (the link fell) lets a held reading go unjudged and uncounted.
 */
class GlitchFilter<T>(private val bpmOf: (T) -> Int, private val onDrop: (Glitch) -> Unit = {}) {
    companion object {
        const val JUMP = 40
        const val HOLD_MS = 3_000L
        const val NEIGHBOUR_MS = 10_000L
    }

    private var prev: Int? = null
    private var prevAt = 0L
    private var held: T? = null
    private var heldAt = 0L

    /** The readings to use now, oldest first (none, this one, or a held one and this one). */
    fun offer(t: Long, x: T): List<T> {
        val out = ArrayList<T>(2)
        val xb = bpmOf(x)
        held?.let { h ->
            held = null
            val hb = bpmOf(h)
            if (abs(xb - hb) > JUMP) onDrop(Glitch(heldAt, hb, prev ?: 0, xb))
            else { out += h; prev = hb; prevAt = heldAt }
        }
        val p = prev?.takeIf { t - prevAt <= NEIGHBOUR_MS }
        if (p == null || abs(xb - p) <= JUMP) { out += x; prev = xb; prevAt = t } else { held = x; heldAt = t }
        return out
    }

    /** Once a second: a held reading with no next after [HOLD_MS] is dropped (not confirmed). */
    fun tick(t: Long) {
        val h = held ?: return
        if (t - heldAt < HOLD_MS) return
        held = null
        onDrop(Glitch(heldAt, bpmOf(h), prev ?: 0, null))
    }

    /** The link fell or came back: forget the neighbours. */
    fun reset() { held = null; prev = null; prevAt = 0L }

    val holding: Boolean get() = held != null
}

/** W13's counts for the screens: today's drops and the last 7 days', the newest first. */
object Glitches {
    const val KEEP_DAYS = 30L

    fun today(all: List<Glitch>, today: LocalDate, zone: ZoneId): List<Glitch> =
        all.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == today }.sortedByDescending { it.t }

    fun lastDays(all: List<Glitch>, today: LocalDate, zone: ZoneId, days: Long = 7): Int =
        all.count { !Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate().isBefore(today.minusDays(days - 1)) }

    fun keep(all: List<Glitch>, nowMs: Long): List<Glitch> = all.filter { nowMs - it.t <= KEEP_DAYS * 86_400_000L }

    /** "3 readings dropped today" (never silent: 0 is said too). */
    fun words(n: Int): String = when (n) {
        0 -> "No readings dropped today"
        1 -> "1 reading dropped today"
        else -> "$n readings dropped today"
    }

    fun line(g: Glitch, zone: ZoneId): String =
        "${clockOf(g.t, zone, true)} · ${g.bpm} " + (g.after?.let { "between ${g.before} and $it" } ?: "after ${g.before}, no next reading within 3 s")
}

// ---------------------------------------------------------------- Y6 the simulated heart source

enum class SimPattern(val words: String, val line: String) {
    REST("Rest", "about 62, moving a little with each breath"),
    CLIMB("Climb", "70 up to 165 over 3 minutes, held 2 minutes, then back down"),
    DROP("Drop", "165 falling back to 75, as after a hard effort, then up again"),
}

/**
 * Round 7 C-173: the simulation is refused while a band test runs: a running test reads only the band's real beats, and
 * the simulation would starve it (its field shows "–", a breathing test counts fewer seconds, walk-to-run walks read "no
 * reading"). The other way round, a band test refuses to start while the simulation is on (LabGate.SIM).
 */
object SimGate {
    const val BAND_TEST = "A band test is running, and it reads only your band's real heart rate. Stop the test, then turn the simulation on."

    /** The words to show when switching the simulation [on] is refused; [testKind] = the running test's kind (null = none runs). */
    fun refusal(on: Boolean, testKind: String?): String? =
        if (on && testKind != null && testKind in LabTests.BAND) BAND_TEST else null
}

/** Y6: a made-up live heart rate, the same for the same second (no randomness: a test and a film see one curve). */
object SimHeart {
    const val MIN = 40
    const val MAX = 200

    private fun ease(x: Double): Double = x.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

    /** -1, 0 or 1 by second, fixed. */
    fun wobble(t: Int): Int = (((t.toLong() * 2_654_435_761L) ushr 13) % 3).toInt() - 1

    /** The made-up bpm [t] seconds after the simulation started. */
    fun bpm(p: SimPattern, t: Int): Int {
        val s = t.coerceAtLeast(0)
        val v = when (p) {
            SimPattern.REST -> 62 + 2 * sin(2 * PI * s / 5.0) + 3 * sin(2 * PI * s / 97.0)
            SimPattern.CLIMB -> {
                val c = s % 480
                when {
                    c < 60 -> 70.0
                    c < 240 -> 70 + 95 * ease((c - 60) / 180.0)
                    c < 360 -> 165 + 2 * sin(2 * PI * c / 11.0)
                    else -> 80 + 85 * exp(-(c - 360) / 35.0)
                }
            }
            SimPattern.DROP -> {
                val c = s % 300
                when {
                    c < 30 -> 165 + 2 * sin(2 * PI * c / 7.0)
                    c < 240 -> 75 + 90 * exp(-(c - 30) / 40.0)
                    else -> 75 + 90 * ease((c - 240) / 60.0)
                }
            }
        }
        return (v.roundToInt() + wobble(s)).coerceIn(MIN, MAX)
    }

    /** One made-up beat interval for [bpm] (the beat animation and the live HRV readout follow it). */
    fun rrMs(bpm: Int): Int = (60_000.0 / bpm).roundToInt()

    /** The last [n] seconds up to [t] (index n - 1 = now), 0 before the start: Heart now's last-3-minutes line. */
    fun last(p: SimPattern, t: Int, n: Int): IntArray = IntArray(n) { k -> (t - (n - 1 - k)).let { s -> if (s < 0) 0 else bpm(p, s) } }
}

// ---------------------------------------------------------------- W1 the accuracy audit

/** One local day for the audit: its first millisecond, the live seconds Air Live kept (bpm a byte), the synced minutes. */
class AuditDay(val startMs: Long, val live: ByteArray?, val synced: IntArray?)

/** One minute both sources have. */
data class AuditMin(val t: Long, val live: Int, val synced: Int) {
    val gap: Int get() = live - synced
}

enum class AuditWord { THIN, AGREE, CLOSE, APART }

/**
 * W1 over the minutes where both exist: [within2] of [shared] within 2 beats, the average gap live minus synced
 * ([meanGap]) and its size ([meanAbs]), [smooth] = how much the synced line moves minute to minute against the live one
 * (mean step synced / mean step live over back-to-back shared minutes; under 1 = smoother), the [worst] 5 minutes.
 */
data class Audit(
    val shared: Int, val within2: Int, val meanGap: Double, val meanAbs: Double, val smooth: Double?, val steps: Int,
    val worst: List<AuditMin>, val liveMin: Int, val syncedMin: Int, val days: Int,
) {
    val share: Double get() = if (shared == 0) 0.0 else within2.toDouble() / shared
}

object AccuracyAudit {
    const val DAYS = 7
    /** A live minute counts with 20 readings or more in it (the band sends about one a second). */
    const val MIN_READS = 20
    /** Fewer shared minutes than this: not shown. */
    const val MIN_SHARED = 60
    const val MIN_STEPS = 30

    fun audit(days: List<AuditDay>): Audit {
        val shared = ArrayList<AuditMin>()
        var stepS = 0.0; var stepL = 0.0; var steps = 0
        var liveMin = 0; var syncedMin = 0; var withBoth = 0
        for (d in days) {
            val secs = d.live
            val n = maxOf(secs?.size?.div(60) ?: 0, d.synced?.size ?: 0)
            if (n == 0) continue
            val ls = secs?.let { HeartMerge.minuteStats(it, it.size / 60) }
            var before: AuditMin? = null
            var any = false
            for (m in 0 until n) {
                val lv = ls?.takeIf { m < it.n.size && it.n[m] >= MIN_READS }?.mean?.get(m) ?: 0
                val sv = d.synced?.getOrNull(m)?.takeIf { it > 0 } ?: 0
                if (lv > 0) liveMin++
                if (sv > 0) syncedMin++
                if (lv > 0 && sv > 0) {
                    val a = AuditMin(d.startMs + m * 60_000L, lv, sv)
                    shared += a
                    any = true
                    before?.let { b -> if (a.t - b.t == 60_000L) { stepS += abs(a.synced - b.synced); stepL += abs(a.live - b.live); steps++ } }
                    before = a
                } else before = null
            }
            if (any) withBoth++
        }
        val within = shared.count { abs(it.gap) <= 2 }
        val mean = if (shared.isEmpty()) 0.0 else shared.sumOf { it.gap }.toDouble() / shared.size
        val meanAbs = if (shared.isEmpty()) 0.0 else shared.sumOf { abs(it.gap) }.toDouble() / shared.size
        val smooth = if (steps >= MIN_STEPS && stepL > 0) stepS / stepL else null
        val worst = shared.sortedWith(compareByDescending<AuditMin> { abs(it.gap) }.thenBy { it.t }).take(5)
        return Audit(shared.size, within, mean, meanAbs, smooth, steps, worst, liveMin, syncedMin, withBoth)
    }

    fun word(a: Audit): AuditWord = when {
        a.shared < MIN_SHARED -> AuditWord.THIN
        a.share >= 0.8 && abs(a.meanGap) <= 1.5 -> AuditWord.AGREE
        a.share >= 0.6 || a.meanAbs <= 4.0 -> AuditWord.CLOSE
        else -> AuditWord.APART
    }

    /** The plain verdict: which way the two differ and by how much. */
    fun verdict(a: Audit): String {
        if (a.shared < MIN_SHARED) return "Needs $MIN_SHARED minutes when both sources have a reading · ${a.shared} so far. Wear the band with Air Live linked, then let it sync."
        val pct = (a.share * 100).roundToInt()
        val g = String.format(java.util.Locale.US, "%.1f", abs(a.meanGap))
        val dir = when {
            abs(a.meanGap) < 0.05 -> "no lean either way on average"
            a.meanGap > 0 -> "the live reading runs $g above the synced one on average"
            else -> "the live reading runs $g below the synced one on average"
        }
        return when (word(a)) {
            AuditWord.AGREE -> "The two agree: $pct % of ${Fmt.count(a.shared)} shared minutes within 2 beats; $dir."
            AuditWord.CLOSE -> "Mostly close: $pct % of ${Fmt.count(a.shared)} shared minutes within 2 beats; $dir."
            else -> "The two sources disagree: only $pct % of ${Fmt.count(a.shared)} shared minutes within 2 beats; $dir. One of them is off: check the band's fit."
        }
    }

    /** "The synced line moves 38 % less from minute to minute than the live one." */
    fun smoothWords(s: Double?): String? = s?.let {
        val p = ((1 - it) * 100).roundToInt()
        when {
            p >= 1 -> "The synced line moves $p % less from minute to minute than the live one"
            p <= -1 -> "The synced line moves ${-p} % more from minute to minute than the live one"
            else -> "The synced line moves as much from minute to minute as the live one"
        }
    }
}

// ---------------------------------------------------------------- Y3 the gap healer

/** One stretch of the heart record and where it came from ([HrSrc.NONE] = no reading, a gap of 3 minutes or more). */
data class Stretch(val fromMs: Long, val toMs: Long, val src: HrSrc) {
    val minutes: Int get() = ((toMs - fromMs) / 60_000L).toInt()
}

/** 5.2 B6 Y3: the stretches of the recording that starts at [start] (Record a route's own screen); [heal] null = no heart
 *  record is kept for its minutes. */
data class RecStretches(val start: Long, val heal: Heal?)

/** A span's stretches and the live holes the synced minutes filled ([healed] minutes). */
data class Heal(val fromMs: Long, val toMs: Long, val stretches: List<Stretch>, val liveMin: Int, val syncedMin: Int, val healed: Int, val noneMin: Int)

object GapHealer {
    /**
     * The minutes from [fromMs] to [toMs] over merged days (HeartDay: per minute the band's live or synced reading, never
     * averaged), as stretches by source; a hole of 1 or 2 minutes joins the stretch before it. [afterFirstLive] = start at
     * the first live minute (Heart now: the day's live record); otherwise the whole span (a recording, which wanted live
     * all through). [healed] = synced minutes after the first live minute: holes in the live link the sync filled.
     */
    fun heal(days: List<HeartDay>, fromMs: Long, toMs: Long, afterFirstLive: Boolean): Heal? {
        val mins = ArrayList<Pair<Long, HrSrc>>()
        for (d in days.sortedBy { it.startMs }) {
            for (m in 0 until d.minutes) {
                val t = d.startMs + m * 60_000L
                if (t < fromMs || t >= toMs || m >= d.upTo) continue
                mins += t to d.srcAt(m)
            }
        }
        val start = if (afterFirstLive) mins.indexOfFirst { it.second == HrSrc.LIVE }.takeIf { it >= 0 } ?: return null else 0
        val use = mins.subList(start, mins.size)
        if (use.isEmpty()) return null
        val runs = ArrayList<Stretch>()
        for ((t, src) in use) {
            val last = runs.lastOrNull()
            if (last != null && last.src == src && last.toMs == t) runs[runs.size - 1] = last.copy(toMs = t + 60_000L)
            else runs += Stretch(t, t + 60_000L, src)
        }
        // a hole under HeartMerge.GAP_MIN minutes is not a gap: it joins the stretch before it (or after it, at the start)
        val joined = ArrayList<Stretch>()
        for (r in runs) {
            val last = joined.lastOrNull()
            when {
                r.src == HrSrc.NONE && r.minutes < HeartMerge.GAP_MIN && last != null -> joined[joined.size - 1] = last.copy(toMs = r.toMs)
                last != null && last.src == r.src -> joined[joined.size - 1] = last.copy(toMs = r.toMs)
                last != null && last.src == HrSrc.NONE && last.minutes < HeartMerge.GAP_MIN -> joined[joined.size - 1] = r.copy(fromMs = last.fromMs)
                else -> joined += r
            }
        }
        val live = use.count { it.second == HrSrc.LIVE }
        val synced = use.count { it.second == HrSrc.SYNCED }
        val none = use.count { it.second == HrSrc.NONE }
        val firstLive = use.indexOfFirst { it.second == HrSrc.LIVE }
        val healed = if (firstLive < 0) 0 else use.drop(firstLive).count { it.second == HrSrc.SYNCED }
        return Heal(use.first().first, use.last().first + 60_000L, joined, live, synced, healed, none)
    }

    /**
     * 5.2 B6 Y3: one recording's stretches, from its start to its end over each day it touches (a recording past
     * midnight reads both days); [day] gives a kept heart day (null = not kept). Null = no minute of it is kept.
     */
    fun recording(startMs: Long, endMs: Long, zone: ZoneId, day: (LocalDate) -> HeartDay?): Heal? {
        if (endMs <= startMs) return null
        // 5.2 V10: the merged days run from the day's end (DayClock), so the days a recording falls in are counted the same way
        val a = DayClock.dayOfMs(startMs, zone)
        val b = DayClock.dayOfMs(endMs - 1, zone)
        val days = generateSequence(a) { it.plusDays(1) }.takeWhile { !it.isAfter(b) }.mapNotNull(day).toList()
        return heal(days, startMs, endMs, afterFirstLive = false)
    }

    fun srcWords(s: HrSrc): String = when (s) {
        HrSrc.LIVE -> "Band live"
        HrSrc.SYNCED -> "Band synced"
        HrSrc.NONE -> "No reading"
    }

    /** "Band live 10:00–10:42 · Band synced 10:42–10:51 · Band live 10:51–11:20" (the newest [n] stretches). */
    fun line(h: Heal, zone: ZoneId, n: Int = 6): String =
        h.stretches.takeLast(n).joinToString(" · ") { "${srcWords(it.src)} ${clockOf(it.fromMs, zone)}–${clockOf(it.toMs, zone)}" }
}

// ---------------------------------------------------------------- Y4 link lost or band off?

/** How the live heart stopped: the link fell, the link stayed but no heart rate came, or the phone's Bluetooth was off. */
enum class DropKind { LINK, SILENT, BT_OFF }

/** What the band's own record says about a dropout, once a sync covers it. */
enum class Cause(val chip: String, val words: String, val warn: Boolean) {
    OUT_OF_RANGE("out of range", "Out of range", true),
    OFF_WRIST("off the wrist", "Off the wrist", true),
    SHARING_OFF("sharing off", "Sharing off", true),
    BT_OFF("Bluetooth off", "Bluetooth off", true),
    UNCLEAR("not clear", "Not clear", false),
}

/**
 * A stretch with no live heart while Air Live wanted the band ([toMs] null = still going). [heartMin] / [stepMin] of
 * [coveredMin] = the band's synced minutes with a heart reading / steps inside the part a sync has covered.
 */
data class Dropout(
    val fromMs: Long, val toMs: Long?, val kind: DropKind, val phoneMoving: Boolean,
    val cause: Cause? = null, val coveredMin: Int = 0, val heartMin: Int = 0, val stepMin: Int = 0, val final: Boolean = false,
) {
    fun minutes(nowMs: Long): Int = (((toMs ?: nowMs) - fromMs) / 60_000L).toInt()

    fun line(): String = listOf(fromMs, toMs ?: "", kind.name, if (phoneMoving) 1 else 0, cause?.name ?: "", coveredMin, heartMin, stepMin, if (final) 1 else 0).joinToString(",")

    companion object {
        fun parse(s: String): Dropout? = try {
            val p = s.split(',')
            Dropout(
                p[0].toLong(), p[1].takeIf { it.isNotBlank() }?.toLong(), DropKind.valueOf(p[2]), p[3] == "1",
                p[4].takeIf { it.isNotBlank() }?.let { Cause.valueOf(it) }, p[5].toInt(), p[6].toInt(), p[7].toInt(), p[8] == "1",
            )
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Y4's watcher, fed once a second: a dropout opens when Air Live wants the band and the newest real beat is 10 s or more
 * old (it starts at that beat); its kind is fixed at the start. A beat closes it; so does letting the band go. A link that
 * comes back without a heart rate closes a LINK dropout and opens a SILENT one.
 */
class DropoutTracker {
    companion object {
        const val OPEN_MS = 10_000L
        /** Kept and listed from 1 minute; judged from 3 (the band's synced record is by the minute). */
        const val KEEP_MS = 60_000L
        const val JUDGE_MS = 3 * 60_000L
    }

    var open: Dropout? = null
        private set

    /** Returns a dropout that just closed (kept if [KEEP_MS] or longer), else null. */
    fun second(now: Long, wanted: Boolean, linked: Boolean, lastBeat: Long, btOn: Boolean, moving: Boolean): Dropout? {
        val o = open
        if (o != null) {
            if (!wanted) return close(now)
            if (o.kind == DropKind.LINK && linked && btOn) {
                val done = close(now)
                open = Dropout(now, null, DropKind.SILENT, moving)
                return done
            }
            if (o.kind == DropKind.BT_OFF && btOn) {
                val done = close(now)
                open = Dropout(now, null, if (linked) DropKind.SILENT else DropKind.LINK, moving)
                return done
            }
            return null
        }
        if (wanted && lastBeat > 0 && now - lastBeat >= OPEN_MS) {
            open = Dropout(lastBeat, null, if (!btOn) DropKind.BT_OFF else if (linked) DropKind.SILENT else DropKind.LINK, moving)
        }
        return null
    }

    /** A real beat came in: the open dropout ends here. */
    fun beat(now: Long): Dropout? = if (open != null) close(now) else null

    /** The band was let go (Disconnect): nothing more is wanted. */
    fun letGo(now: Long): Dropout? = if (open != null) close(now) else null

    fun clear() { open = null }

    private fun close(now: Long): Dropout? {
        val o = open ?: return null
        open = null
        val d = o.copy(toMs = now)
        return if (now - o.fromMs >= KEEP_MS) d else null
    }
}

object Causes {
    /**
     * The verdict from the band's own synced record. [mins] = (heart bpm or 0, steps) for each minute of the dropout a sync
     * has covered so far ([coveredToMs] = the newest record synced). Bluetooth off is known at once. Under 3 covered minutes:
     * no verdict yet ("Not known yet"). Heart readings in half the minutes or more = the band was worn: a dropped link =
     * Out of range, a link with no heart rate = Sharing off. No heart reading and no step at all = Off the wrist. Anything
     * else = Not clear. [final] once the sync covers the whole, closed dropout.
     */
    fun judge(d: Dropout, mins: List<Pair<Int, Int>>, coveredToMs: Long?, nowMs: Long): Dropout {
        if (d.kind == DropKind.BT_OFF) return d.copy(cause = Cause.BT_OFF, final = d.toMs != null)
        val end = d.toMs ?: nowMs
        if (end - d.fromMs < DropoutTracker.JUDGE_MS) return d.copy(cause = null, final = d.toMs != null)
        if (coveredToMs == null || mins.size < 3) return d.copy(cause = null, coveredMin = mins.size, final = false)
        val heart = mins.count { it.first > 0 }
        val steps = mins.count { it.second > 0 }
        val cause = when {
            heart * 2 >= mins.size -> if (d.kind == DropKind.SILENT) Cause.SHARING_OFF else Cause.OUT_OF_RANGE
            heart == 0 && steps == 0 -> Cause.OFF_WRIST
            else -> Cause.UNCLEAR
        }
        return d.copy(cause = cause, coveredMin = mins.size, heartMin = heart, stepMin = steps, final = d.toMs != null && coveredToMs >= end)
    }

    /** The minute starts a dropout covers up to [coveredToMs] (whole minutes inside it). */
    fun minuteStarts(d: Dropout, coveredToMs: Long, nowMs: Long): List<Long> {
        val end = minOf(d.toMs ?: nowMs, coveredToMs)
        val first = (d.fromMs + 59_999L) / 60_000L * 60_000L
        val out = ArrayList<Long>()
        var t = first
        while (t + 60_000L <= end) { out += t; t += 60_000L }
        return out
    }

    /** "Heart readings in 41 of 44 synced minutes: worn, but out of the phone's reach. Phone moving when it began." */
    fun why(d: Dropout): String = when {
        d.kind == DropKind.BT_OFF -> "The phone's Bluetooth was off."
        d.cause == null -> if (d.toMs != null && d.toMs - d.fromMs < DropoutTracker.JUDGE_MS) "The band's synced record is by the minute: 3 are needed."
            else "Said once the band's next sync covers it."
        d.cause == Cause.OFF_WRIST -> "No heart reading and no step in ${d.coveredMin} synced minutes: not worn."
        d.cause == Cause.UNCLEAR -> "Heart readings in ${d.heartMin} of ${d.coveredMin} synced minutes: worn part of the time."
        else -> "Heart readings in ${d.heartMin} of ${d.coveredMin} synced minutes: worn" +
            (if (d.cause == Cause.SHARING_OFF) " and linked, but not sharing its heart rate." else ", but out of the phone's reach.")
    } + (if (d.kind != DropKind.BT_OFF) (if (d.phoneMoving) " Phone moving when it began." else " Phone still when it began.") else "")

    fun keep(all: List<Dropout>, nowMs: Long): List<Dropout> = all.filter { nowMs - (it.toMs ?: nowMs) <= Glitches.KEEP_DAYS * 86_400_000L }.takeLast(40)
}

// ---------------------------------------------------------------- state, commands, words

/** What the live-link checks show (OutUi.guard). */
data class GuardUi(
    val ready: Boolean = false,
    /** Y6: the simulated heart source runs (every live screen shows the "Simulated" banner; nothing is saved). */
    val sim: Boolean = false,
    val simPattern: SimPattern = SimPattern.REST,
    val simSince: Long = 0L,
    /** W13: today's dropped readings (the count, the newest 5) and the count over 7 days. */
    val dropsToday: Int = 0,
    val lastDrops: List<Glitch> = emptyList(),
    val drops7: Int = 0,
    /** W1: the newest audit (null = not worked out yet) and when. */
    val audit: Audit? = null,
    val auditAt: Long = 0L,
    val auditBusy: Boolean = false,
    /** Y3: today's live record by stretch, and the newest recording's. */
    val today: Heal? = null,
    val session: Heal? = null,
    /** 5.2 B6 Y3: the stretches of the recording shown on Record a route (any age, worked out when it is picked). */
    val rec: RecStretches? = null,
    /** Y4: the last dropouts, oldest first; the newest may still be going (toMs null). */
    val dropouts: List<Dropout> = emptyList(),
) {
    /** 5.2 B6 Y3: the stretches Record a route shows: only those of the recording on the map, never while recording. */
    fun recFor(shown: Long?, recording: Boolean): RecStretches? = rec?.takeIf { !recording && shown != null && it.start == shown }
}

sealed interface GuardCmd {
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : GuardCmd
    /** Y6: the simulated source on or off. */
    data class Sim(val on: Boolean) : GuardCmd
    data class Pattern(val p: SimPattern) : GuardCmd
    /** W1: work the audit out again now. */
    data object Audit : GuardCmd
}

object GuardText {
    /** One privacy paragraph (empty = nothing to add). */
    const val PRIVACY = "Live heart checks (4.6): the readings the glitch filter dropped (time, value and the readings on " +
        "either side) and the times the live heart stopped (start, end, what the band's sync said) are kept on this phone " +
        "for 30 days, in the app's private storage. The accuracy audit and the stretch lists are worked out when shown and " +
        "not kept. The simulated heart source keeps nothing and is never saved to your history. Nothing leaves the phone."
}

internal fun clockOf(ms: Long, zone: ZoneId, secs: Boolean = false): String {
    val t = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
    return if (secs) String.format(java.util.Locale.US, "%02d:%02d:%02d", t.hour, t.minute, t.second) else Fmt.clock(t)
}

/** Y4: the band chip's words when the cause of a dropout is known ("out of range", "off the wrist", "sharing off"); null = no claim. */
fun linkCauseNote(s: UiState, nowMs: Long): Pair<String, Boolean>? {
    val g = s.out.guard
    if (g.sim) return "Air · simulated" to false
    if (heartLive(s)) return null
    val d = g.dropouts.lastOrNull()?.takeIf { it.toMs == null } ?: return null
    val c = d.cause
    if (c == null) {
        if (d.kind != DropKind.BT_OFF && nowMs - d.fromMs < DropoutTracker.JUDGE_MS) return null
        return bandChipNote(s, nowMs) ?: ("Air · not known yet" to false)
    }
    return "Air · ${c.chip}" to c.warn
}
