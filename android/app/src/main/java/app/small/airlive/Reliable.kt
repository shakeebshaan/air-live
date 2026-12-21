package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.max

// 4.6 Numbers you can trust, the recorder (fork R): Y1 reliability checklist with a real screen-off test, Y2 crash-safe
// recording, W14 coverage report. Pure logic here (JVM tests); the Android side in ReliableAndroid.kt; the screens in
// ClearReliable.kt.
//
// Y2, what the recorder saved before 4.6 (checked in Engine.kt): the CSV log was flushed every 30 rows (up to 30 s lost
// when Android stopped the app), the route file every 30 GPS points, and the session joined the list (tracks/index.csv)
// only at Stop: a session Android stopped never showed up, its route file stayed behind unlisted. Since 4.6 both files
// are flushed every second and a checkpoint (rely/rec.json) is written after them.

/** What the recorder checks show (OutUi.rely). */
data class RelyUi(
    val ready: Boolean = false,
    /** Y2: the newest checkpoint written while recording (wall clock, ms); null = none yet in this session. */
    val cpAt: Long? = null,
    /** Y2: this session was picked up after Android stopped the app. */
    val picked: PickedUp? = null,
    /** Y2: the last session was closed at start because its last checkpoint was too old (shown until the next recording). */
    val closed: ClosedRec? = null,
    /** Y1: the phone's settings as last read (null = not read yet). */
    val checks: RelyChecks? = null,
    /** Y1: the running screen-off test (null = none). */
    val test: ScreenTest? = null,
    /** Y1: why a test could not start. */
    val testNote: String? = null,
    /** Y1: the kept results, newest last (10 at most). */
    val results: List<TestResult> = emptyList(),
    /** W14: the coverage report. */
    val cover: CoverUi? = null,
)

sealed interface RelyCmd {
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : RelyCmd
    /** Y1: the Permissions screen is on show (read the settings every few seconds) or gone. */
    data class Watch(val on: Boolean) : RelyCmd
    /** Y1: open the system page that fixes a check ("bt", "exact", "dnd"); battery, notifications and Nearby devices go
     *  through Setup's own Turn on. */
    data class Fix(val key: String) : RelyCmd
    data object StartTest : RelyCmd
    data object StopTest : RelyCmd
    /** W14. */
    data object MakeReport : RelyCmd
    data object CopyReport : RelyCmd
    data object ShareReport : RelyCmd
}

object RelyText {
    /** One privacy paragraph (empty = nothing to add). */
    const val PRIVACY = "The recorder and its checks (4.6): while a recording runs, where it stands is written to this phone once a " +
        "second (a checkpoint, deleted when the recording ends), so a session Android stopped can be picked up. The last 10 " +
        "screen-off test results are kept on this phone. The coverage report counts Health Connect records by type, with no " +
        "values; it leaves the phone only if you copy or share it."
}

// ---------------------------------------------------------------- Y2 crash-safe recording

/**
 * Y2: where a recording stands, written once a second after the CSV log and the route file are flushed. [log] is the
 * CSV's path on this phone, [trackStart] names the route file (tracks/<trackStart>.csv), [at] is when it was written;
 * [stops] and [missingS] add up the stops Android caused in this session and the seconds they cost. [sim] = a second of
 * this recording had the Y6 simulated heart rate: such a recording is never kept, so it is never picked up either.
 */
data class RecCheckpoint(
    val start: Long,
    val trackStart: Long,
    val log: String,
    val rows: Int,
    val splits: Int,
    val zoneSecs: List<Int>,
    val at: Long,
    val stops: Int = 0,
    val missingS: Long = 0,
    val sim: Boolean = false,
) {
    fun json(): String = Json.write(jObj(
        "v" to jNum(1), "start" to jNum(start.toDouble()), "trackStart" to jNum(trackStart.toDouble()), "log" to jStr(log),
        "rows" to jNum(rows), "splits" to jNum(splits), "zoneSecs" to jArr(zoneSecs.map { jNum(it) }), "at" to jNum(at.toDouble()),
        "stops" to jNum(stops), "missingS" to jNum(missingS.toDouble()), "sim" to J.Bool(sim),
    ))

    companion object {
        fun parse(s: String): RecCheckpoint? = try {
            val o = Json.parse(s) as? J.Obj
            if (o == null) null else {
                val start = o.num("start")?.toLong()
                val log = o.str("log")
                val at = o.num("at")?.toLong()
                if (start == null || log.isNullOrEmpty() || at == null) null
                else RecCheckpoint(
                    start, o.num("trackStart")?.toLong() ?: start, log, o.num("rows")?.toInt() ?: 0, o.num("splits")?.toInt() ?: 0,
                    o.arr("zoneSecs")?.l?.mapNotNull { (it as? J.Num)?.v?.toInt() }.orEmpty(), at,
                    o.num("stops")?.toInt() ?: 0, o.num("missingS")?.toLong() ?: 0,
                    // a checkpoint with a broken sim field is treated as simulated: dropping a session beats keeping made-up beats
                    o["sim"].let { it != null && (it as? J.Bool)?.v != false },
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** Y2: what to do with a checkpoint found when the app starts. */
sealed interface RecPick {
    /** Under [RecResume.LIMIT_MS] old: carry on in the same files; [gapMs] = the time the stop cost. */
    data class Resume(val cp: RecCheckpoint, val gapMs: Long) : RecPick
    /** Older: close the session with what was saved. */
    data class Close(val cp: RecCheckpoint) : RecPick
    /** Y6: the recording had simulated seconds: its log, route and checkpoint are deleted, nothing is listed. */
    data class Drop(val cp: RecCheckpoint) : RecPick
}

object RecResume {
    /** A session whose last checkpoint is under 10 minutes old is picked up; an older one is closed; a simulated one is dropped. */
    const val LIMIT_MS = 10 * 60_000L

    fun decide(cp: RecCheckpoint, now: Long): RecPick {
        if (cp.sim) return RecPick.Drop(cp)
        val gap = (now - cp.at).coerceAtLeast(0) // a clock set back counts as no gap
        return if (gap < LIMIT_MS) RecPick.Resume(cp, gap) else RecPick.Close(cp)
    }

    /** The route file's lines back as points (a half-written last line is skipped). */
    fun points(lines: List<String>): List<Pt> = lines.mapNotNull { if (it.isBlank()) null else Pt.parse(it) }
}

/** Y2: the session was picked up: Android stopped the app at [at] (the last checkpoint), it came back at [back]. */
data class PickedUp(val at: Long, val back: Long, val missingS: Long, val stops: Int)

/** Y2: a session closed at start: Android stopped the app at [at]; [metres] and [points] = the route saved up to then. */
data class ClosedRec(val at: Long, val start: Long, val metres: Double?, val points: Int)

/** Y2: the dot on a recording, from the age of the newest checkpoint. */
enum class RecDot(val word: String, val tone: Tone) { HEALTHY("Healthy", Tone.GOOD), LATE("Late", Tone.WATCH), STOPPED("Stopped", Tone.LOW) }

object RecHealth {
    const val HEALTHY_MS = 3_000L
    const val LATE_MS = 30_000L

    /** Healthy: the newest checkpoint is 3 s old or less; Late: up to 30 s; Stopped: older. */
    fun of(ageMs: Long): RecDot = when {
        ageMs <= HEALTHY_MS -> RecDot.HEALTHY
        ageMs <= LATE_MS -> RecDot.LATE
        else -> RecDot.STOPPED
    }
}

// ---------------------------------------------------------------- Y1 reliability checklist and the screen-off test

/** Y1: what recording with the screen off needs, read from the phone (made-up in the tests). */
data class RelyChecks(
    /** PowerManager.isIgnoringBatteryOptimizations ("Unrestricted"). */
    val battery: Boolean,
    /** ActivityManager.isBackgroundRestricted: the user picked "Restricted". */
    val bgRestricted: Boolean = false,
    val notify: Boolean,
    /** Bluetooth switched on on the phone. */
    val btOn: Boolean,
    /** Nearby devices allowed for Air Live (always true before Android 12). */
    val btAllowed: Boolean,
    /** Alarms and reminders (exact alarms) allowed. */
    val exact: Boolean,
    /** Do Not Disturb on: a line, never a failure. */
    val dnd: Boolean,
)

/** One line of the checklist: [ok] null = for your information only. */
data class CheckRow(val key: String, val title: String, val ok: Boolean?, val line: String)

object RelyList {
    fun rows(c: RelyChecks): List<CheckRow> = listOf(
        CheckRow(
            "battery", "Battery use", c.battery && !c.bgRestricted,
            when {
                c.bgRestricted -> "Restricted: Android stops Air Live in the background. Set it to Unrestricted"
                c.battery -> "Unrestricted: Android leaves a recording running with the screen off"
                else -> "Optimised: Android may pause Air Live with the screen off. Set it to Unrestricted"
            },
        ),
        CheckRow(
            "notify", "Notifications", c.notify,
            if (c.notify) "On: a recording shows its notification, which keeps it running"
            else "Off: a recording cannot show its notification, so Android may stop it",
        ),
        CheckRow(
            "bt", "Bluetooth", c.btOn && c.btAllowed,
            when {
                !c.btAllowed -> "Nearby devices is off for Air Live: it cannot reach the band"
                !c.btOn -> "Off on this phone: the band's live heart rate cannot come in"
                else -> "On and allowed: the band's live heart rate can come in"
            },
        ),
        CheckRow(
            "exact", "Alarms and reminders", c.exact,
            if (c.exact) "Allowed: timed alerts come on time with the screen off" else "Not allowed: timed alerts may come late with the screen off",
        ),
        CheckRow(
            "dnd", "Do Not Disturb", null,
            if (c.dnd) "On: alerts stay quiet; a recording itself keeps running" else "Off: alerts can sound",
        ),
    )

    /** The checks that can stop a recording with the screen off. */
    fun blockers(c: RelyChecks): List<CheckRow> = rows(c).filter { it.ok == false && it.key != "exact" }
}

/** Y1: one second of a running test. [heartAgeS] = seconds since the band's newest reading (null = none known). */
data class TestSample(val t: Long, val screenOff: Boolean, val heartAgeS: Int?, val service: Boolean)

/**
 * Y1: a running 2-minute screen-off test, fed once a second. [offAt] = when the screen first went off; [lastHeartAt] =
 * the newest fresh reading seen; [heartStopS] = the screen-off second the readings first stopped (gap over 10 s);
 * [pauseMaxS] = the longest stretch without a tick (Air Live paused); [onAgainS] = the screen came back on after this many
 * seconds off (ends the test).
 */
data class ScreenTest(
    val startedAt: Long,
    val lastHeartAt: Long = startedAt,
    val offAt: Long? = null,
    val lastT: Long = startedAt,
    val heartGapMaxS: Int = 0,
    val heartStopS: Int? = null,
    val pauseMaxS: Int = 0,
    val serviceDownS: Int = 0,
    val onAgainS: Int? = null,
) {
    fun offS(now: Long): Int = offAt?.let { ((now - it) / 1000).toInt().coerceAtLeast(0) } ?: 0
}

enum class Verdict(val word: String, val tone: Tone) { PASS("Pass", Tone.GOOD), FAIL("Failed", Tone.WATCH), INCOMPLETE("Not finished", Tone.NEUTRAL) }

/** Y1: a finished test, kept in rely/tests.csv. */
data class TestResult(
    val at: Long, val verdict: Verdict, val offS: Int, val heartGapS: Int, val pauseS: Int, val serviceOk: Boolean, val reason: String,
) {
    fun line(): String = listOf(at, verdict.name, offS, heartGapS, pauseS, if (serviceOk) 1 else 0, reason.replace('\n', ' ')).joinToString(",")

    companion object {
        fun parse(s: String): TestResult? = try {
            val p = s.split(',', limit = 7)
            if (p.size < 7) null
            else TestResult(p[0].toLong(), Verdict.valueOf(p[1]), p[2].toInt(), p[3].toInt(), p[4].toInt(), p[5] == "1", p[6])
        } catch (_: Exception) {
            null
        }
    }
}

object ScreenTests {
    /** Screen-off seconds the test needs. */
    const val LENGTH_S = 120
    /** Seconds to turn the screen off after the start. */
    const val WAIT_S = 60
    /** A gap between readings longer than this = the readings stopped. */
    const val HEART_GAP_S = 10
    /** A stretch without a tick longer than this = Air Live was paused. */
    const val PAUSE_S = 10
    /** A reading this fresh counts as coming in. */
    private const val FRESH_S = 2
    /** Results kept. */
    const val KEEP = 10

    fun feed(t: ScreenTest, x: TestSample): ScreenTest {
        if (t.onAgainS != null) return t
        val lastHeart = if (x.heartAgeS != null && x.heartAgeS <= FRESH_S) max(t.lastHeartAt, x.t - x.heartAgeS * 1000L) else t.lastHeartAt
        val off = t.offAt
        if (off == null) {
            return t.copy(lastT = x.t, lastHeartAt = lastHeart, offAt = if (x.screenOff) x.t else null)
        }
        val offS = ((x.t - off) / 1000).toInt()
        if (!x.screenOff) return t.copy(lastT = x.t, lastHeartAt = lastHeart, onAgainS = offS)
        val pause = (((x.t - t.lastT) / 1000) - 1).toInt().coerceAtLeast(0)
        val gap = ((x.t - lastHeart) / 1000).toInt().coerceAtLeast(0)
        val stop = t.heartStopS ?: if (gap > HEART_GAP_S) max(0, offS - gap) else null
        return t.copy(
            lastT = x.t, lastHeartAt = lastHeart, heartGapMaxS = max(t.heartGapMaxS, gap), heartStopS = stop,
            pauseMaxS = max(t.pauseMaxS, pause), serviceDownS = t.serviceDownS + if (x.service) 0 else 1,
        )
    }

    /** The test is over: 2 minutes off, the screen came back on, or it was never turned off within a minute. */
    fun done(t: ScreenTest, now: Long): Boolean = when {
        t.onAgainS != null -> true
        t.offAt == null -> now - t.startedAt >= WAIT_S * 1000L
        else -> now - t.offAt >= LENGTH_S * 1000L
    }

    fun result(t: ScreenTest, now: Long, c: RelyChecks?): TestResult {
        val offS = t.onAgainS ?: t.offS(now)
        fun incomplete(why: String) = TestResult(now, Verdict.INCOMPLETE, offS, t.heartGapMaxS, t.pauseMaxS, t.serviceDownS <= 2, why)
        if (t.offAt == null) return incomplete("The screen was not turned off within a minute: start the test, then press the power button.")
        if (t.onAgainS != null && t.onAgainS < LENGTH_S) {
            return incomplete("The screen came on after ${relySecs(t.onAgainS.toLong())}: run it again and leave the phone until the 2 minutes are up.")
        }
        val fails = ArrayList<String>()
        if (t.pauseMaxS > PAUSE_S) fails += "Air Live was paused for ${relySecs(t.pauseMaxS.toLong())} with the screen off"
        if (t.heartGapMaxS > HEART_GAP_S) {
            val s = t.heartStopS ?: 0
            fails += if (s <= 1) "no heart readings came with the screen off" else "readings stopped after ${relySecs(s.toLong())} with the screen off"
        }
        if (t.serviceDownS > 2) fails += "the recording service was not running"
        val serviceOk = t.serviceDownS <= 2
        if (fails.isEmpty()) {
            return TestResult(now, Verdict.PASS, offS, t.heartGapMaxS, t.pauseMaxS, serviceOk,
                "${relySecs(offS.toLong())} with the screen off; the longest gap between readings was ${relySecs(t.heartGapMaxS.toLong())}.")
        }
        val hint = c?.let { RelyList.blockers(it).firstOrNull() }?.let { ": " + hintOf(it.key, c) } ?: ""
        return TestResult(now, Verdict.FAIL, offS, t.heartGapMaxS, t.pauseMaxS, serviceOk, fails.joinToString("; ").replaceFirstChar { it.uppercase() } + hint + ".")
    }

    /** A test that was running when Android closed Air Live (found at the next start). */
    fun killed(startedAt: Long, now: Long): TestResult =
        TestResult(now, Verdict.FAIL, 0, 0, 0, false, "Android closed Air Live during the test (started ${relyClock(startedAt, ZoneId.systemDefault())}): set its battery use to Unrestricted and run it again.")

    private fun hintOf(key: String, c: RelyChecks): String = when (key) {
        "battery" -> if (c.bgRestricted) "battery use is Restricted for Air Live" else "battery optimisation is on for Air Live"
        "notify" -> "notifications are off for Air Live"
        "bt" -> if (!c.btAllowed) "Nearby devices is off for Air Live" else "Bluetooth is off"
        else -> key
    }

    /** The kept list after adding [r] (newest last, [KEEP] at most). */
    fun keep(list: List<TestResult>, r: TestResult): List<TestResult> = (list + r).takeLast(KEEP)
}

// ---------------------------------------------------------------- W14 coverage report

/** W14: one Health Connect type as read: [times] = each reading's time from the band's app (ms); [records] its records;
 *  [others] = records from other apps (counted, never named). */
data class CovIn(
    val name: String,
    val allowed: Boolean,
    val available: Boolean = true,
    val times: List<Long> = emptyList(),
    val records: Int = 0,
    val others: Int = 0,
)

enum class CovState { WRITES, NONE, NOT_ALLOWED, NOT_AVAILABLE }

/** W14: one type in the report: counts per day (oldest first, today so far), the usual spacing, the biggest gap and the
 *  hours of the day it covers (median over days with any). */
data class CovRow(
    val name: String, val state: CovState, val samples: Int = 0, val records: Int = 0, val perDay: List<Int> = emptyList(),
    val spacingS: Long? = null, val gapS: Long? = null, val hours: Int? = null, val others: Int = 0,
)

data class CovMeta(val app: String, val sdk: Int, val source: String?, val madeAt: Long, val zone: ZoneId, val days: Int = 7)

/** [nights] = SpO2 readings in each of the band's nights (oldest first); null = no band night in the window. */
data class CovReport(val rows: List<CovRow>, val nights: List<Int>?, val text: String, val madeAt: Long)

data class CoverUi(val busy: Boolean = false, val report: CovReport? = null, val error: String? = null, val copied: Boolean = false)

object Coverage {
    /** A night oxygen spread (P10) needs more than this many SpO2 readings a night. */
    const val SPO2_NIGHT = 10

    fun firstDay(now: Long, zone: ZoneId, days: Int = 7): LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays((days - 1).toLong())

    fun row(i: CovIn, now: Long, zone: ZoneId, days: Int = 7): CovRow {
        if (!i.available) return CovRow(i.name, CovState.NOT_AVAILABLE)
        if (!i.allowed) return CovRow(i.name, CovState.NOT_ALLOWED)
        val first = firstDay(now, zone, days)
        val ts = i.times.filter { it <= now && !Instant.ofEpochMilli(it).atZone(zone).toLocalDate().isBefore(first) }.sorted()
        if (ts.isEmpty()) return CovRow(i.name, CovState.NONE, others = i.others)
        val byDay = ts.groupBy { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        val perDay = (0 until days).map { byDay[first.plusDays(it.toLong())]?.size ?: 0 }
        val diffs = ts.zipWithNext { a, b -> b - a }.filter { it > 0 }
        val spacing = if (diffs.isEmpty()) null else diffs.sorted()[diffs.size / 2] / 1000
        val gap = diffs.maxOrNull()?.let { it / 1000 }
        val hours = byDay.values.map { d -> d.map { Instant.ofEpochMilli(it).atZone(zone).hour }.toSet().size }.sorted().let { it[it.size / 2] }
        return CovRow(i.name, CovState.WRITES, ts.size, i.records, perDay, spacing, gap, hours, i.others)
    }

    /** SpO2 readings inside each band night ([sleeps] = start to end, ms), oldest night first. */
    fun nights(spo2: List<Long>, sleeps: List<Pair<Long, Long>>): List<Int> =
        sleeps.sortedBy { it.first }.map { (a, b) -> spo2.count { it in a..b } }

    fun build(ins: List<CovIn>, sleeps: List<Pair<Long, Long>>, spo2: List<Long>, meta: CovMeta): CovReport {
        val rows = ins.map { row(it, meta.madeAt, meta.zone, meta.days) }
        val first = firstDay(meta.madeAt, meta.zone, meta.days)
        val inWindow = sleeps.filter { it.second <= meta.madeAt && !Instant.ofEpochMilli(it.second).atZone(meta.zone).toLocalDate().isBefore(first) }
        val nights = if (inWindow.isEmpty()) null else nights(spo2, inWindow)
        return CovReport(rows, nights, text(rows, nights, meta), meta.madeAt)
    }

    /** One line for a type: "Heart rate: 58,210 readings in 1,203 records · a day 8,402, ... · usual spacing 10 s ...". */
    fun line(r: CovRow, days: Int = 7): String = r.name + ": " + when (r.state) {
        CovState.NOT_AVAILABLE -> "not available in this phone's Health Connect"
        CovState.NOT_ALLOWED -> "not allowed in Health Connect (Settings > Permissions)"
        CovState.NONE -> "none in $days days" + others(r)
        CovState.WRITES -> buildList {
            val recs = "${count(r.records)} record" + if (r.records == 1) "" else "s"
            add(if (r.samples == r.records) recs else "${count(r.samples)} readings in $recs")
            add("a day " + r.perDay.joinToString(", ") { count(it) } + " (oldest first, today so far)")
            r.spacingS?.let { add("usual spacing ${relySecs(it)}") }
            r.gapS?.let { add("biggest gap ${relySecs(it)}") }
            r.hours?.let { add("$it of 24 hours a day (median)") }
        }.joinToString(" · ") + others(r)
    }

    private fun others(r: CovRow) = if (r.others > 0) " · ${count(r.others)} more from other apps, not counted" else ""

    /** The SpO2-a-night line (it settles P10's question). */
    fun nightsLine(nights: List<Int>?): String =
        if (nights == null) "Oxygen (SpO2) readings a night: no band night in the window, not known"
        else "Oxygen (SpO2) readings a night, band nights oldest first: ${nights.joinToString(", ")} · median ${nights.sorted()[nights.size / 2]} · " +
            "a night oxygen card needs more than $SPO2_NIGHT a night"

    fun text(rows: List<CovRow>, nights: List<Int>?, m: CovMeta): String {
        val made = Instant.ofEpochMilli(m.madeAt).atZone(m.zone)
        val first = firstDay(m.madeAt, m.zone, m.days)
        return buildString {
            appendLine("Air Live ${m.app} · Health Connect coverage report")
            appendLine("Made ${day(made.toLocalDate())} ${relyClock(m.madeAt, m.zone)} · Android SDK ${m.sdk}")
            appendLine(m.source?.let { "Source: $it (the band's records); other apps' records are counted, never named" }
                ?: "Source: no band records found yet; every app's records are counted together")
            appendLine("Window: ${day(first)} to ${day(made.toLocalDate())} (${m.days} days, today so far)")
            appendLine("Counts only: no values, no names, no device ids.")
            appendLine()
            rows.filter { it.state == CovState.WRITES }.forEach { appendLine(line(it, m.days)) }
            rows.filter { it.state != CovState.WRITES }.forEach { appendLine(line(it, m.days)) }
            appendLine()
            append(nightsLine(nights))
        }
    }
}

// ---------------------------------------------------------------- words

object RelyWords {
    /** On screen a duration never splits over two lines ("42 min" stays together): no-break spaces. */
    private fun nbSecs(s: Long): String = relySecs(s).replace(' ', '\u00A0')

    /** "Healthy · saved 1 s ago", "Late · last saved 12 s ago", "Stopped · last saved 2 min ago". */
    fun dot(d: RecDot, ageS: Long): String = when (d) {
        RecDot.HEALTHY -> "Healthy · saved ${nbSecs(ageS.coerceAtLeast(0))} ago"
        else -> "${d.word} · last saved ${nbSecs(ageS)} ago"
    }

    fun picked(p: PickedUp, zone: ZoneId): String =
        "Picked up after a stop at ${relyClock(p.at, zone)} · ${nbSecs(p.missingS)} missing" + if (p.stops > 1) " (${p.stops} stops in this session)" else ""

    fun closed(c: ClosedRec, zone: ZoneId): String =
        "Stopped at ${relyClock(c.at, zone)} when Android closed Air Live; saved up to then" + when {
            c.points >= 2 && c.metres != null -> " (${dist(c.metres).replace(' ', '\u00A0')}, ${nbSecs((c.at - c.start) / 1000)})."
            else -> " (${nbSecs((c.at - c.start) / 1000)} of heart rate; no route)."
        }
}

/** 45 s, 1 min 20 s, 24 min, 3 h 10 m, 3 h as Fmt.dur says them (plain spaces: the report is pasted as text). */
internal fun relySecs(s: Long): String = when {
    s < 60 -> "$s s"
    s < 600 -> if (s % 60 == 0L) "${s / 60} min" else "${s / 60} min ${s % 60} s"
    s < 3600 -> "${(s + 30) / 60} min"
    else -> ((s + 30) / 60).let { m -> if (m % 60 == 0L) "${m / 60} h" else "${m / 60} h ${m % 60} m" }
}

private fun count(n: Int): String = String.format(Locale.US, "%,d", n)
private fun dist(m: Double): String = if (m < 1000) "${m.toInt()} m" else String.format(Locale.US, "%.1f km", m / 1000)
private fun day(d: LocalDate): String = "${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK).take(3)} ${d.year}"
internal fun relyClock(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).let { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) }
