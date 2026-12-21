package app.small.airlive

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.14 fork D: doors other apps on this phone can use, each off until you switch it on (Settings > Outside the app).
 * - Z9 a read-only door: a ContentProvider (DoorsAndroid.kt DoorsProvider, authority [DoorKeys.AUTHORITY]) other apps read a
 *   copy of worked-out numbers through, one group at a time. Each group sits behind a permission this app DEFINES
 *   (dangerous: Android asks you per app and group) AND the in-app allow list; every read is logged (app, group, time);
 *   insert, update, delete and files refuse. Disabled in the manifest; enabled with PackageManager while the switch is on.
 * - Z10 start and stop a recording or a session from an automation app: an activity trampoline (AutoActivity), disabled in
 *   the manifest and enabled while the switch is on. It calls what the H17 shortcuts and I5 tags call (Engine.toggleRecord /
 *   stopRecord, LabCmd.Start("session") / Stop); a broadcast could not start the recording's foreground service on Android
 *   12+ (see [AutoRules]).
 * - Z12 the buzz inbox: other apps ask for one wrist buzz through BuzzInbox (an exported receiver behind a permission this
 *   app defines, plus the allow list), and the breathing coach (A3, LabHeart.kt BreathTest) can pace you by buzz. Only while
 *   the band buzz (L2) is on AND has buzzed this phone's band once; every band buzz goes through L2's BandBuzzer and its
 *   rules (one per request, none within 20 s of the last, Google Health's sync first, off after 2 refusals).
 * Pure here: the keys, the contract, the numbers for the door, the rules and the logs. Android glue in DoorsAndroid.kt.
 */

/** The switches, settings and names of the three doors (fixed: other apps and the manifest use them). */
object DoorKeys {
    const val Z9 = "z9.on"
    /** Z9's allow list: "package|group" items joined with ';'. */
    const val Z9_ALLOW = "z9.allow"
    const val Z10 = "z10.on"
    const val Z12 = "z12.on"
    /** Z12: pace the breathing coach by buzz. */
    const val Z12_COACH = "z12.coach"
    /** Z12's allow list: packages joined with ';'. */
    const val Z12_ALLOW = "z12.allow"
    /** When L2 first buzzed this phone's band (epoch ms), seen by this part; absent = not yet. */
    const val Z12_PROVEN = "z12.proven"
    /** The switches that enable or disable a component. */
    val COMPONENTS = setOf(Z9, Z10, Z12)

    const val PKG = "app.small.airlive"
    const val AUTHORITY = "app.small.airlive.doors"
    const val BUZZ_ACTION = "app.small.airlive.action.BUZZ"
    const val BUZZ_PERM = "app.small.airlive.permission.BUZZ_BAND"
    /** Z12: a PendingIntent the asking app made itself (Android names its maker: the app's identity before Android 14). */
    const val EXTRA_APP = "app"
    /** Z12: a few words on why (shown in the log, 40 characters at most). */
    const val EXTRA_WHY = "why"
    /** Z10: the session's tag (optional; else the last one used). */
    const val EXTRA_TAG = "tag"
    const val AUTO_CLASS = "app.small.airlive.AutoActivity"
}

// ---------------------------------------------------------------- the logs

/** The three doors, each with its own log file under filesDir/doors/. */
enum class Door(val file: String) { READ("reads.log"), AUTO("auto.log"), BUZZ("buzz.log") }

/** One line of a door's log: when, which app (its package as Android named it; empty = not named), what, done or not, why. */
data class DoorLog(val t: Long, val app: String, val what: String, val ok: Boolean, val why: String) {
    fun line(): String = listOf(t.toString(), clean(app), clean(what), if (ok) "1" else "0", clean(why)).joinToString("\t")

    companion object {
        fun clean(s: String): String = s.replace(Regex("[\\t\\r\\n]+"), " ").trim().take(120)

        fun parse(l: String): DoorLog? {
            val p = l.split('\t')
            if (p.size < 5) return null
            val t = p[0].toLongOrNull() ?: return null
            return DoorLog(t, p[1], p[2], p[3] == "1", p[4])
        }
    }
}

object DoorLogs {
    /** Lines kept in memory and shown (the newest). */
    const val SHOW = 200
    /** A log file is cut back to its newest [KEEP] lines once it passes [TRIM_AT]. */
    const val KEEP = 500
    const val TRIM_AT = 1_000
    /** The breathing coach's lines in the buzz log (not a package name). */
    const val COACH = "coach"

    fun parse(text: String): List<DoorLog> = text.lineSequence().mapNotNull(DoorLog::parse).sortedBy { it.t }.toList()
    fun text(l: List<DoorLog>): String = l.joinToString("") { it.line() + "\n" }
    fun shown(l: List<DoorLog>): List<DoorLog> = if (l.size > SHOW) l.takeLast(SHOW) else l
}

/** What the door screens draw (OutUi.doors). */
data class DoorsUi(
    val ready: Boolean = false,
    /** Z9: each read (app, group, rows or why refused), oldest first, the newest [DoorLogs.SHOW]. */
    val reads: List<DoorLog> = emptyList(),
    /** Z10: each command received. */
    val autos: List<DoorLog> = emptyList(),
    /** Z12: each buzz asked for (an app or the breathing coach), buzzed or why not. */
    val buzzes: List<DoorLog> = emptyList(),
    /** App names for the packages in the logs and allow lists (read from the phone; a package Android hides keeps its package name). */
    val labels: Map<String, String> = emptyMap(),
    /** Z9: when the numbers for the door were last written (null = none kept: the door is closed or nothing written yet). */
    val numbersAt: Long? = null,
) {
    fun log(d: Door): List<DoorLog> = when (d) {
        Door.READ -> reads
        Door.AUTO -> autos
        Door.BUZZ -> buzzes
    }

    fun add(d: Door, e: DoorLog): DoorsUi = when (d) {
        Door.READ -> copy(reads = DoorLogs.shown(reads + e))
        Door.AUTO -> copy(autos = DoorLogs.shown(autos + e))
        Door.BUZZ -> copy(buzzes = DoorLogs.shown(buzzes + e))
    }

    /** The name to show for [app]. */
    fun name(app: String): String = when {
        app == DoorLogs.COACH -> "Breathing coach"
        app.isEmpty() -> "An app Android did not name"
        else -> labels[app] ?: app
    }
}

sealed interface DoorsCmd {
    /** Delete all data removed filesDir/doors: drop the live state too. */
    data object Cleared : DoorsCmd
    /** Allow [item] through [door] (Z9: "package|group"; Z12: a package), or take it off the list. */
    data class Allow(val door: Door, val item: String, val on: Boolean) : DoorsCmd
    /** Read the logs and the app names again (a door screen opened). */
    data object Refresh : DoorsCmd
}

// ---------------------------------------------------------------- Z9 the read-only door

/** Z9's groups: each its own permission this app defines; an app asks for, and you allow, one group at a time. */
enum class DoorGroup(val id: String, val title: String, val perm: String, val what: String) {
    SCORES("scores", "Scores", "app.small.airlive.permission.READ_SCORES", "readiness, sleep score, strain, training load and sleep debt"),
    ZONES("zones", "Zones", "app.small.airlive.permission.READ_ZONES", "your five heart rate zones' bounds and today's minutes in each");

    companion object {
        fun of(id: String?): DoorGroup? = entries.firstOrNull { it.id == id }
    }
}

/** One path of the door: its group, its columns (name to what it holds) in the order the rows give them. */
data class DoorPath(val path: String, val group: DoorGroup, val columns: List<Pair<String, String>>) {
    val uri: String get() = "content://${DoorKeys.AUTHORITY}/$path"
    val names: Array<String> get() = columns.map { it.first }.toTypedArray()
}

/** Z9's contract (on its screen and in the report): the authority, the paths, the columns and their units. Query only. */
object DoorContract {
    private const val WRITTEN = "when Air Live wrote the row for the door (epoch milliseconds)"
    val PATHS: List<DoorPath> = listOf(
        DoorPath("scores", DoorGroup.SCORES, listOf(
            "name" to "readiness, sleep_score, strain, training_load or sleep_debt",
            "value" to "the number",
            "unit" to "score_0_100 (readiness, sleep_score), edwards_zone_minutes (strain), acute_chronic_ratio (training_load), minutes (sleep_debt)",
            "label" to "the word Air Live shows with it, if any",
            "day" to "the day the number belongs to (yyyy-mm-dd)",
            "based_on" to "the nights or days behind it",
            "written_at" to WRITTEN,
        )),
        DoorPath("zones/bounds", DoorGroup.ZONES, listOf(
            "zone" to "1 to 5",
            "name" to "warm-up, easy, aerobic, threshold or max",
            "from_bpm" to "the zone's lowest heart rate (beats a minute)",
            "to_bpm" to "the zone's highest heart rate (beats a minute)",
            "method" to "how the bounds are set",
            "written_at" to WRITTEN,
        )),
        DoorPath("zones/today", DoorGroup.ZONES, listOf(
            "zone" to "0 (below zone 1) to 5",
            "name" to "rest, warm-up, easy, aerobic, threshold or max",
            "minutes" to "today's minutes in the zone so far, from the band's heart rate",
            "day" to "today (yyyy-mm-dd)",
            "written_at" to WRITTEN,
        )),
    )

    fun path(p: String?): DoorPath? = p?.trim('/')?.let { q -> PATHS.firstOrNull { it.path == q } }

    /** The whole contract as text (the Copy button). */
    fun text(): String = buildString {
        append("Air Live read-only door (query only; insert, update, delete and files are refused)\n")
        append("Authority: ${DoorKeys.AUTHORITY}\n")
        for (p in PATHS) {
            append("\n${p.uri}\nPermission: ${p.group.perm}\n")
            for ((c, w) in p.columns) append("  $c: $w\n")
        }
    }
}

/** Why a read is refused (null = it may read); the words go to the log. */
object DoorRules {
    const val OFF = "Refused: the door is switched off"
    const val NO_APP = "Refused: Android did not name the app"
    const val NO_PATH = "Refused: no such path"
    const val NO_PERM = "Refused: no Android permission for this group"
    const val NOT_ALLOWED = "Refused: not on your allow list yet"

    fun read(on: Boolean, app: String?, path: DoorPath?, hasPerm: Boolean, allow: Set<String>): String? = when {
        !on -> OFF
        app.isNullOrEmpty() -> NO_APP
        path == null -> NO_PATH
        !hasPerm -> NO_PERM
        item(app, path.group) !in allow -> NOT_ALLOWED
        else -> null
    }

    /** A Z9 allow-list item. */
    fun item(app: String, g: DoorGroup): String = "$app|${g.id}"

    /** A package name as Android writes them (letters, digits, '_' and '.'). */
    fun isPkg(p: String): Boolean = p.length in 3..200 && p.all { it.isLetterOrDigit() || it == '.' || it == '_' } && '.' in p

    fun allowSet(v: String?): Set<String> = v?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
    fun allowLine(s: Set<String>): String? = s.filter { it.isNotBlank() }.sorted().joinToString(";").ifEmpty { null }

    /** Z9: the (app, group) pairs refused for the allow list and not allowed now, newest first (the "Allow" rows). */
    fun asked(log: List<DoorLog>, allow: Set<String>): List<Pair<String, DoorGroup>> =
        log.asReversed().filter { !it.ok && it.why == NOT_ALLOWED && isPkg(it.app) }
            .mapNotNull { e -> DoorGroup.of(e.what)?.let { e.app to it } }
            .distinct().filter { (a, g) -> item(a, g) !in allow }

    /** Z12: the apps refused for the allow list and not allowed now, newest first. */
    fun askedApps(log: List<DoorLog>, allow: Set<String>): List<String> =
        log.asReversed().filter { !it.ok && it.why == NOT_ALLOWED && isPkg(it.app) }.map { it.app }.distinct().filter { it !in allow }

    /** Z9: the allowed pairs, in the list's order. */
    fun allowed(allow: Set<String>): List<Pair<String, DoorGroup>> = allow.sorted().mapNotNull { i ->
        val a = i.substringBefore('|'); val g = DoorGroup.of(i.substringAfter('|', ""))
        if (g == null || !isPkg(a)) null else a to g
    }
}

/** A score row of the door. */
data class ScoreRow(val name: String, val value: Double, val unit: String, val label: String, val day: LocalDate?, val basedOn: String)
/** A zone's bounds. */
data class BoundRow(val zone: Int, val name: String, val from: Int, val to: Int, val method: String)
/** Today's minutes in a zone. */
data class ZoneMinRow(val zone: Int, val name: String, val minutes: Int, val day: LocalDate)

/**
 * Z9: the numbers the door gives, written to filesDir/doors/numbers.tsv once a minute while the door is open and they
 * changed (and every 15 minutes regardless); the provider reads that file, so a read works with the app's screen closed and
 * each row says when it was written ([at]) and the day it belongs to: a number is never handed out as "now" when it is not.
 */
data class DoorSnap(val at: Long, val day: LocalDate, val scores: List<ScoreRow>, val bounds: List<BoundRow>, val today: List<ZoneMinRow>) {
    fun text(): String = buildString {
        append("at\t$at\t$day\n")
        for (r in scores) append(listOf("score", r.name, num(r.value), r.unit, r.label, r.day?.toString().orEmpty(), r.basedOn).joinToString("\t", postfix = "\n"))
        for (b in bounds) append(listOf("bound", b.zone, b.name, b.from, b.to, b.method).joinToString("\t", postfix = "\n"))
        for (m in today) append(listOf("mins", m.zone, m.name, m.minutes, m.day).joinToString("\t", postfix = "\n"))
    }

    /** The rows of [p], each in its columns' order (the last column is written_at). */
    fun rows(p: DoorPath): List<List<Any?>> = when (p.path) {
        "scores" -> scores.map { listOf(it.name, it.value, it.unit, it.label, it.day?.toString(), it.basedOn, at) }
        "zones/bounds" -> bounds.map { listOf(it.zone, it.name, it.from, it.to, it.method, at) }
        "zones/today" -> today.map { listOf(it.zone, it.name, it.minutes, it.day.toString(), at) }
        else -> emptyList()
    }

    /** The same numbers as [o] (the time apart). */
    fun same(o: DoorSnap?): Boolean = o != null && o.copy(at = at) == this

    companion object {
        /** How often the numbers are looked at while the door is open, and rewritten when unchanged. */
        const val EVERY_MS = 60_000L
        const val REWRITE_MS = 15 * 60_000L

        private fun num(v: Double): String = if (v == v.roundToInt().toDouble()) v.roundToInt().toString() else String.format(Locale.US, "%.2f", v)
        private fun clean(s: String): String = s.replace(Regex("[\\t\\r\\n]+"), " ").trim()

        /** The zones' words (index 0 = below zone 1). */
        fun zoneName(z: Int): String = Zones.NAMES.getOrElse(z) { "" }.lowercase(Locale.US)

        fun method(z: Zones): String = when {
            z.threshold != null -> "threshold heart rate (Friel), set in Air Live"
            z.realMax != null -> "heart rate reserve (Karvonen) with your measured maximum"
            else -> "heart rate reserve (Karvonen), maximum 220 minus age"
        }

        /** From the app's state now: the scores the app shows, the zones' bounds and today's minutes in each zone (band only). */
        fun of(s: UiState, now: Long, zone: ZoneId): DoorSnap {
            val today = DayClock.dayOfMs(now, zone) // 5.2 V10 (B11): the day you lived (the merged heart day's)
            val i = s.ins
            val sc = ArrayList<ScoreRow>()
            if (i != null) {
                val r = i.readiness
                if (r != null) sc += ScoreRow("readiness", r.score.toDouble(), "score_0_100", clean(r.label), r.date, "${r.nights} nights")
                val ss = i.sleepScore
                if (ss != null) sc += ScoreRow("sleep_score", ss.score.toDouble(), "score_0_100", "", ss.date, "the night ending that day")
                val st = i.strain
                if (st != null) sc += ScoreRow("strain", st.today.toDouble(), "edwards_zone_minutes", st.usualByNow?.let { "usual by now $it" }.orEmpty(), i.today, "today's minutes so far")
                val l = i.load
                val ratio = l?.ratio
                if (l != null && ratio != null) sc += ScoreRow("training_load", Math.round(ratio * 100) / 100.0, "acute_chronic_ratio", clean(l.label), i.today, "${l.days} days")
                val d = i.debt
                if (d != null) sc += ScoreRow("sleep_debt", d.owed.toDouble(), "minutes", "", i.today, "${d.nights} nights")
            }
            val z = s.zones
            val bd = z?.let { zz -> (1..5).map { k -> BoundRow(k, zoneName(k), zz.bounds[k - 1], if (k < 5) zz.bounds[k] - 1 else zz.max, method(zz)) } }.orEmpty()
            val hd = s.heartToday?.takeIf { it.date == today }
            val mn = if (z != null && hd != null) Zones.minutes(hd.perMinute(), z).mapIndexed { k, m -> ZoneMinRow(k, zoneName(k), m, today) } else emptyList()
            return DoorSnap(now, today, sc, bd, mn)
        }

        fun parse(text: String): DoorSnap? {
            var at: Long? = null
            var day: LocalDate? = null
            val sc = ArrayList<ScoreRow>()
            val bd = ArrayList<BoundRow>()
            val mn = ArrayList<ZoneMinRow>()
            for (l in text.lineSequence()) {
                val p = l.split('\t')
                try {
                    when (p[0]) {
                        "at" -> { at = p[1].toLong(); day = LocalDate.parse(p[2]) }
                        "score" -> sc += ScoreRow(p[1], p[2].toDouble(), p[3], p[4], p[5].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }, p[6])
                        "bound" -> bd += BoundRow(p[1].toInt(), p[2], p[3].toInt(), p[4].toInt(), p[5])
                        "mins" -> mn += ZoneMinRow(p[1].toInt(), p[2], p[3].toInt(), LocalDate.parse(p[4]))
                    }
                } catch (_: Exception) {}
            }
            val t = at ?: return null
            val d = day ?: return null
            return DoorSnap(t, d, sc, bd, mn)
        }
    }
}

// ---------------------------------------------------------------- Z10 start and stop from automation apps

/** Z10's commands: the intent actions an automation app sends to AutoActivity. */
enum class AutoCmd(val action: String, val words: String) {
    RECORD_START("app.small.airlive.auto.RECORD_START", "Start recording"),
    RECORD_STOP("app.small.airlive.auto.RECORD_STOP", "Stop recording"),
    SESSION_START("app.small.airlive.auto.SESSION_START", "Start a session"),
    SESSION_STOP("app.small.airlive.auto.SESSION_STOP", "Stop the session");

    companion object {
        fun of(action: String?): AutoCmd? = entries.firstOrNull { it.action == action }
    }
}

/**
 * Z10: what a command does now. Why an activity and not a broadcast: from Android 12 an app in the background may not
 * start a foreground service (the recording's) from a broadcast, and from Android 14 a location-type service started from
 * the background gets no location; an activity of the app on screen, even a see-through one for a moment, lifts both. The
 * automation app may start it when it is on screen itself or holds "Display over other apps" (Android's background
 * activity start rules).
 */
object AutoRules {
    enum class Act { START_RECORD, STOP_RECORD, START_SESSION, STOP_SESSION, NONE }

    data class Plan(val act: Act, val ok: Boolean, val words: String, val tag: String = "")

    /** C-6 / C-24: why no command may run now (demo mode, the app lock), or null. */
    fun held(demo: Boolean, locked: Boolean): String? = when {
        demo -> "demo mode is on, nothing was started"
        locked -> "Air Live is locked, open it to unlock first"
        else -> null
    }

    const val OFF = "Refused: start and stop from automation apps is off"

    fun plan(cmd: AutoCmd?, on: Boolean, recording: Boolean, labRunning: Boolean, labKind: String?, tag: String?): Plan = when {
        cmd == null -> Plan(Act.NONE, false, "Refused: not a command Air Live knows")
        !on -> Plan(Act.NONE, false, OFF)
        cmd == AutoCmd.RECORD_START -> if (recording) Plan(Act.NONE, true, "Already recording") else Plan(Act.START_RECORD, true, "Recording started")
        cmd == AutoCmd.RECORD_STOP -> if (!recording) Plan(Act.NONE, true, "Not recording: nothing to stop") else Plan(Act.STOP_RECORD, true, "Recording stopped")
        cmd == AutoCmd.SESSION_START -> when {
            labRunning && labKind == "session" -> Plan(Act.NONE, true, "A session is already running")
            labRunning -> Plan(Act.NONE, false, "Not started: another heart test is running")
            tag.isNullOrEmpty() -> Plan(Act.START_SESSION, true, "Session started")
            else -> Plan(Act.START_SESSION, true, "Session started: $tag", tag)
        }
        else -> if (labRunning && labKind == "session") Plan(Act.STOP_SESSION, true, "Session stopped") else Plan(Act.NONE, true, "No session running: nothing to stop")
    }

    /** A session tag from another app: letters, digits, spaces, '-' and '_', 24 characters at most; null = none. */
    fun cleanTag(t: String?): String? = t?.replace(Regex("[^\\p{L}\\p{N} _-]"), "")?.replace(Regex(" +"), " ")?.trim()?.take(24)?.trim()?.takeIf { it.isNotEmpty() }

    /** The same command from a computer over USB (adb shell), for checking it. */
    fun shell(c: AutoCmd): String = "am start -a ${c.action} -n ${DoorKeys.PKG}/.AutoActivity"
}

// ---------------------------------------------------------------- Z12 the buzz inbox

object BuzzInboxRules {
    /** L2's own spacing: none within 20 s of the last band buzz. */
    const val GAP_MS = 20_000L
    /** Words from an asking app, at most. */
    const val WHY_MAX = 40

    /** L2 has buzzed this phone's band: its last try says "Buzzed". */
    fun proven(b: BuzzUi): Boolean = b.lastOk == true && b.last == BuzzOutcome.DONE.words

    /** Why the inbox and the coach's band buzz cannot be on yet (null = they can): L2 on AND it has buzzed this band once. */
    fun gate(b: BuzzUi, proven: Boolean): String? = when {
        !b.available -> b.unavailable ?: "This phone cannot run the band buzz"
        !b.on -> b.offReason?.let { "The band buzz is off: ${it.trimEnd('.')}" } ?: "Switch on the band buzz first: MOVE > Hours moved and Move reminder > Buzz the band too"
        !proven -> "The band buzz has not buzzed this band yet: tap Buzz my band now once (MOVE > Hours moved and Move reminder)"
        else -> null
    }

    /**
     * One request: why it is not passed to the band (null = ask L2 for one band buzz). [coach] = the breathing coach (no
     * app, no allow list). [lastAt] = the last band buzz asked for through the inbox or the coach (epoch ms).
     */
    fun decide(on: Boolean, gate: String?, app: String?, coach: Boolean, hasPerm: Boolean, allow: Set<String>, busy: Boolean, lastAt: Long?, now: Long): String? = when {
        !on -> if (coach) "Not buzzed: pacing by buzz is off" else "Refused: the buzz inbox is off"
        gate != null -> "Not buzzed: ${gate.replaceFirstChar { it.lowercase(Locale.US) }}"
        !coach && app.isNullOrEmpty() -> "Refused: the request did not say which app sent it"
        !coach && !hasPerm -> "Refused: no Android permission for the buzz"
        !coach && app !in allow -> DoorRules.NOT_ALLOWED
        busy -> "Not buzzed: the band is busy with another buzz"
        lastAt != null && now - lastAt in 0 until GAP_MS -> "Not buzzed: within 20 s of the last band buzz"
        else -> null
    }

    fun cleanWhy(w: String?): String? = w?.replace(Regex("[\\t\\r\\n]+"), " ")?.trim()?.take(WHY_MAX)?.trim()?.takeIf { it.isNotEmpty() }
}

/** Z12: the breathing coach (A3) paced by buzz. The phone marks every phase change; the band marks a breath in at most every 20 s. */
object CoachRules {
    /** L2's 20 s plus 1 s for the coach's once-a-second tick, so a band beat never lands inside L2's 20 s. */
    const val BAND_GAP_S = 21.0
    val PHONE_IN = longArrayOf(0, 70)
    val PHONE_OUT = longArrayOf(0, 35, 70, 35)

    /** The band marks every [every]-th breath in, starting with the first. */
    fun every(cycleS: Double): Int = max(1, ceil(BAND_GAP_S / cycleS - 1e-9).toInt())

    /** "every 3rd breath in, every 30 seconds" at [pace] breaths a minute. */
    fun words(pace: Double): String {
        val c = 60.0 / pace
        val k = every(c)
        val secs = (k * c).roundToInt()
        return if (k == 1) "every breath in, every $secs seconds" else "every ${ordinal(k)} breath in, every $secs seconds"
    }

    private fun ordinal(k: Int): String = when (k) {
        2 -> "2nd"
        3 -> "3rd"
        else -> "${k}th"
    }
}

/**
 * Z12: fed the coach's elapsed time on each tick; buzzes the phone at each change of phase (in, out) and asks the band for
 * a buzz at the start of every [every]-th breath in. [band] goes through L2's rules, which may still skip it.
 */
class CoachPacer(private val cycleS: Double, private val phone: (LongArray) -> Unit, private val band: () -> Unit) {
    val every: Int = CoachRules.every(cycleS)
    private var lastHalf = -1
    var bandAsks = 0
        private set

    fun at(elapsedMs: Long) {
        if (elapsedMs < 0 || cycleS <= 0) return
        val half = (elapsedMs / 1000.0 / (cycleS / 2)).toInt()
        if (half == lastHalf) return
        lastHalf = half
        val breathIn = half % 2 == 0
        phone(if (breathIn) CoachRules.PHONE_IN else CoachRules.PHONE_OUT)
        if (breathIn && (half / 2) % every == 0) { bandAsks++; band() }
    }
}

object CoachPace {
    /** The breathing coach's pacer while "Pace the breathing coach by buzz" is on and the band buzz passed its check; null = the coach as before. */
    fun pacer(env: LabEnv, cycleS: Double): CoachPacer? {
        if (!Out.on(DoorKeys.Z12_COACH)) return null
        val b = env.ui().buzz
        if (BuzzInboxRules.gate(b, Out.pref(DoorKeys.Z12_PROVEN) != null || BuzzInboxRules.proven(b)) != null) return null
        return CoachPacer(cycleS, env.buzz) { DoorsPart.coachBand() }
    }
}

// ---------------------------------------------------------------- the words, the trust layer

object DoorsText {
    /** One privacy paragraph. */
    const val PRIVACY = "Doors for other apps (4.14): all three are off until you switch them on, and they open only to apps on this " +
        "phone. The read-only door gives an app you allowed, one group at a time, the numbers listed on its screen (scores; zone " +
        "bounds and today's minutes in each zone) and nothing else: no minutes, places, notes or names. For it Air Live keeps a " +
        "copy of those numbers (filesDir/doors, deleted when you switch the door off) and a log of each read (the app as Android " +
        "names it, the group, the time). Commands from automation apps and buzz requests are logged the same way (app, time, " +
        "result). The logs stay in the app's private storage on this phone until Delete all history; the apps you allowed are kept " +
        "in the app's private preferences until you remove them. Air Live itself sends nothing off the phone here; an app you " +
        "allowed to read may do with those numbers what that app does."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Doors other apps on this phone can use" to "three ways other apps on this phone can work with Air Live, each off until you switch it on",
        "A read-only door other apps" to "a way for apps you allow to read a copy of some worked-out numbers",
        "Commands an automation app" to "a way for an automation app to start or stop a recording or a session",
        "Wrist buzzes other apps" to "a way for apps you allow, and the breathing coach, to ask for a buzz on the band",
    )
    val NUMS: List<Num> = emptyList()
}

/** The doors' part on the outside hub. */
object DoorsPart : OutPart {
    /** Set by the glue (DoorsAndroid.kt): asks L2 for the coach's band buzz, through the inbox's rules. */
    @Volatile var coachHook: () -> Unit = {}
    private var lastSnapAt = 0L
    private var lastWriteAt = 0L
    private var lastSnap: DoorSnap? = null

    override fun init(app: Context) {
        Out.set { it.copy(doors = it.doors.copy(ready = true)) }
        DoorsDroid.init(app)
    }

    /** The breathing coach asks for a band buzz (CoachPacer). */
    fun coachBand() = try { coachHook() } catch (_: Exception) {}

    override fun onSecond(now: Long, s: UiState) {
        // Z12: L2 has buzzed this phone's band once (kept, so a later failed try does not hide it)
        if (s.out.pref(DoorKeys.Z12_PROVEN) == null && BuzzInboxRules.proven(s.buzz)) Out.setPref(DoorKeys.Z12_PROVEN, s.buzz.lastAt.toString())
        // Z9: the numbers for the door, looked at once a minute while it is open
        if (!s.out.on(DoorKeys.Z9) || now - lastSnapAt < DoorSnap.EVERY_MS) return
        lastSnapAt = now
        val snap = DoorSnap.of(s, now, ZoneId.systemDefault())
        if (snap.same(lastSnap) && now - lastWriteAt < DoorSnap.REWRITE_MS) return
        lastSnap = snap
        lastWriteAt = now
        DoorsDroid.writeSnap(snap)
    }

    override fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Switch -> if (c.key in DoorKeys.COMPONENTS) {
                if (c.key == DoorKeys.Z9) { lastSnap = null; lastSnapAt = 0L }
                DoorsDroid.sync()
            }
            is OutCmd.Doors -> when (val d = c.c) {
                DoorsCmd.Cleared -> {
                    lastSnap = null; lastSnapAt = 0L
                    Out.set { it.copy(doors = DoorsUi(ready = true)) }
                }
                is DoorsCmd.Allow -> {
                    val key = if (d.door == Door.BUZZ) DoorKeys.Z12_ALLOW else DoorKeys.Z9_ALLOW
                    val cur = DoorRules.allowSet(Out.pref(key))
                    Out.setPref(key, DoorRules.allowLine(if (d.on) cur + d.item else cur - d.item))
                }
                DoorsCmd.Refresh -> DoorsDroid.reload()
            }
            else -> {}
        }
    }
}
