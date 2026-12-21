package app.small.airlive

import android.content.Context
import android.net.Uri
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.exp
import kotlin.math.roundToInt

/*
 * Air Live 4.3, fork SURFACES: H2 home-screen widgets, H3 live wallpaper, H5 bedside screen saver, H6 floating heart
 * rate, H8 quick tile, H17 launcher shortcuts. The numbers every surface shows come from one snapshot of the app's
 * state ([LiveSnap]); the words and the decisions are here (pure, tested off the phone), the Android glue is in
 * OutSurfAndroid.kt and the pictures in OutDraw.kt. Every heart value is the band's live reading; a reading older than
 * [LiveSnap.FRESH_MS] is never shown as "now".
 */

/**
 * What the surfaces show, built once a second from the app's state and kept in filesDir/outside/live.txt so a widget
 * redrawn after the app was closed shows the last values with their time.
 */
data class LiveSnap(
    /** When this snapshot was made (epoch ms). */
    val at: Long,
    /** The band's newest heart rate and when it came (epoch ms); null = none since the band linked. */
    val bpm: Int? = null,
    val bpmAt: Long? = null,
    /** The zone of [bpm] (0 = below zone 1 .. 5), null without zones. */
    val zone: Int? = null,
    val linked: Boolean = false,
    /** The band's resting heart rate and its day (today's, else its newest in 30 days). */
    val rest: Int? = null,
    val restDay: LocalDate? = null,
    /** Band steps today and the app's goal. */
    val steps: Long? = null,
    val stepGoal: Int = STEP_GOAL,
    /** Minutes at zone 2 or higher today, from the app's merged minute-by-minute heart rate. */
    val z2: Int? = null,
    /** Last night: minutes asleep, the sleep's start and end (epoch ms), the sleep score, the need. */
    val sleepMin: Int? = null,
    val sleepFrom: Long? = null,
    val sleepTo: Long? = null,
    val sleepScore: Int? = null,
    val sleepNeed: Int = 480,
    /** Readiness score and its pill word (Good / Steady / Low / Watch). */
    val ready: Int? = null,
    val readyWord: String? = null,
    val recording: Boolean = false,
    val recordS: Long = 0,
    val battery: Int? = null,
    /** Today's 24 hours: the zone of each hour's median heart rate (-1 = no minutes that hour). */
    val hours: IntArray = IntArray(24) { -1 },
    /** When [steps] was read in the background with the app closed (null = with the rest, at [at]). */
    val stepsAt: Long? = null,
    /** 5.2 B9 W5: demo mode's made-up sample, never a reading (marked "Sample" on every surface; never stored, not in [line]). */
    val sample: Boolean = false,
) {
    /** The day this snapshot was made on. */
    /** The day the snapshot was taken on (5.2 V10: the day you lived, DayClock). */
    fun day(zone: ZoneId = ZoneId.systemDefault()): LocalDate = DayClock.dayOfMs(at, zone)

    /** H2 with the app closed: today's band steps read in the background at [now] (the rest stays as it was, with its time). */
    fun withSteps(steps: Long?, now: Long): LiveSnap = if (steps == null) this else copy(steps = steps, stepsAt = now)

    /**
     * Round 5 C-106: the widget's background read is the band's steps only; the app stored the merged total (band + the
     * phone's, StepsNow). The same day's stored total is kept when it is higher, so the widget never drops from 9,500 to
     * the band's 8,800 once Android has closed the app.
     */
    fun withBandSteps(band: Long?, now: Long, zone: java.time.ZoneId): LiveSnap {
        if (band == null) return this
        val kept = steps?.takeIf { DayClock.dayOfMs(stepsAt ?: at, zone) == DayClock.dayOfMs(now, zone) } ?: 0L
        return copy(steps = maxOf(band, kept), stepsAt = now)
    }

    /**
     * Round 7 C-130: this snapshot, built from the engine, with [stored] (the widget's newer background read, or the last
     * snapshot pushed) kept when its steps are higher for the same lived day and Air Live is not on screen ([visible]
     * false: the floating heart holds the tick over another app). The engine's band steps then date from the last app
     * open, so the widget never steps back (6,000 -> 4,300 -> 6,000) between its 30-minute reads. On screen the engine
     * reads Health Connect itself and its number is the one the pages show.
     */
    fun keepingSteps(stored: LiveSnap?, visible: Boolean, zone: ZoneId): LiveSnap {
        if (visible || stored == null || stored.sample || sample) return this
        val st = stored.steps ?: return this
        val readAt = stored.stepsAt ?: stored.at
        if (DayClock.dayOfMs(readAt, zone) != day(zone)) return this
        val mine = steps
        return if (mine == null || st > mine) copy(steps = st, stepsAt = readAt) else this
    }

    /** The bpm when it is fresh at [now] (the band's beat at most [FRESH_MS] old), else null. */
    fun bpmNow(now: Long): Int? = bpm?.takeIf { linked && bpmAt != null && now - bpmAt in 0..FRESH_MS }

    /** The fields a widget or the Today ring cares about, without the bpm (saved to disk when they change). */
    fun dayKey(): String = listOf(linked, rest, restDay, steps, z2, sleepMin, sleepFrom, sleepTo, sleepScore, sleepNeed, ready, readyWord,
        recording, battery, hours.joinToString(".")).joinToString("|")

    fun line(): String = listOf(
        at, bpm ?: "", bpmAt ?: "", zone ?: "", if (linked) 1 else 0, rest ?: "", restDay ?: "", steps ?: "", stepGoal, z2 ?: "",
        sleepMin ?: "", sleepFrom ?: "", sleepTo ?: "", sleepScore ?: "", sleepNeed, ready ?: "", readyWord ?: "",
        if (recording) 1 else 0, recordS, battery ?: "", hours.joinToString("."), stepsAt ?: "",
    ).joinToString(",")

    override fun equals(other: Any?): Boolean = other is LiveSnap && other.line() == line()
    override fun hashCode(): Int = line().hashCode()

    companion object {
        const val STEP_GOAL = 10_000
        /** Round 7 P-110: [readyWord] with no [ready] while the morning ratings are due (Brief.rateFirst): the slot says so. */
        const val RATE_FIRST = "Rate first"
        /** The Today widget's Zone 2+ ring fills at 30 minutes (a target, not a band number). */
        /** 6.0 C-59: the WHO's 150 active minutes a week as a day's share (WORKOUTS' guideline line). */
        const val Z2_TARGET = PriceGoals.FIRST_ACTIVE // round 4 C-100: one daily share of the WHO's 150 (22, rounded up)
        /** A beat older than this is not "now" (10 s). */
        const val FRESH_MS = 10_000L

        fun parse(l: String?): LiveSnap? {
            val p = l?.trim()?.split(',') ?: return null
            if (p.size < 21) return null
            fun i(k: Int) = p[k].toIntOrNull()
            fun lg(k: Int) = p[k].toLongOrNull()
            val at = lg(0) ?: return null
            val hours = p[20].split('.').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 24 }?.toIntArray() ?: IntArray(24) { -1 }
            return LiveSnap(
                at = at, bpm = i(1), bpmAt = lg(2), zone = i(3), linked = p[4] == "1", rest = i(5),
                restDay = p[6].takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                steps = lg(7), stepGoal = i(8) ?: STEP_GOAL, z2 = i(9), sleepMin = i(10), sleepFrom = lg(11), sleepTo = lg(12),
                sleepScore = i(13), sleepNeed = i(14) ?: 480, ready = i(15), readyWord = p[16].takeIf { it.isNotEmpty() },
                recording = p[17] == "1", recordS = lg(18) ?: 0, battery = i(19), hours = hours, stepsAt = p.getOrNull(21)?.toLongOrNull(),
            )
        }

        /** The snapshot of the app's real state at [now] (the app's own clock and time zone); in demo mode nothing real. */
        fun of(s: UiState, now: Long, zone: ZoneId = ZoneId.systemDefault()): LiveSnap {
            if (Demo.active) return LiveSnap(now) // 4.14 W5: demo mode on = the real state never reaches a surface
            return shown(s, now, zone)
        }

        /** 5.2 B9 W5: the snapshot of the state a screen shows at [now]: the real one, or demo mode's sample (marked [sample]). */
        fun shown(s: UiState, now: Long, zone: ZoneId = ZoneId.systemDefault()): LiveSnap {
            val today = DayClock.dayOfMs(now, zone) // 5.2 V10 (B11): the day you lived (the merged heart day's)
            val z = s.zones
            val bpm = s.bpm
            val bpmAt = if (bpm != null) now - s.hrStaleS * 1000L else null
            // 6.0 C-97 / C-56 / C-53: the widget reads the same helpers as the pages: today's day only once it is read
            // (HcFresh), the steps number every page shows (StepsNow, the phone's steps merged) and today's own goal
            val day = HcFresh.day(s.copy(hist = HistUi()), today, zone)
            val restToday = day?.restingHr
            val (rest, restDay) = when {
                restToday != null -> restToday to null
                s.restLatest != null -> s.restLatest.first to s.restLatest.second.takeIf { it != today }
                else -> null to null
            }
            val ht = s.heartToday?.takeIf { it.date == today }
            // 6.0 C-59: the widget's ring is today's active minutes by the one rule (ActiveRule, as WORKOUTS counts them),
            // never a fourth "zone 2+" number; the key keeps its old name
            val z2 = if (ht != null && z != null) ht.perMinute().sumOf { b -> if (b == null) 0 else ActiveRule.points(b, z) } else null
            val ins = s.ins
            val r = ins?.readiness?.takeIf { it.date == today } // 6.0 C-57: never an older morning's readiness as today's
            val sc = ins?.sleepScore?.takeIf { it.date == today }
            // round 6 C-149: a night you corrected reads corrected here too; round 7 C-149: the night SLEEP shows (the day
            // line's where the band's day has none)
            val sl = WidgetSleep.of(day, s.out.effort.nights, zone, ins?.year.orEmpty(), today)
            // round 7 P-110: while the morning ratings are due the slot holds the score back and says "Rate first"
            val rate = Brief.rateFirst(s.out, r, now, zone, ins?.year) // round 8 C-176: their morning
            return LiveSnap(
                at = now, bpm = bpm, bpmAt = bpmAt, zone = if (bpm != null && z != null) z.zoneOf(bpm) else null,
                linked = s.connected, rest = rest, restDay = restDay, steps = StepsNow.steps(s.copy(hist = HistUi()), today, zone), stepGoal = stepGoal(s), z2 = z2,
                sleepMin = sl?.asleep, sleepFrom = sl?.start?.toEpochMilli(), sleepTo = sl?.end?.toEpochMilli(),
                sleepScore = sc?.score, sleepNeed = s.sleepNeed,
                ready = r?.score?.takeIf { !rate }, readyWord = if (rate) RATE_FIRST else r?.let { readinessPill(it, ins.offDay != null, ins.advice).second },
                recording = s.recording, recordS = s.recordS, battery = s.batteryPct,
                hours = hourZones(ht, z), sample = Demo.on(s.out),
            )
        }

        /**
         * Each clock hour's median minute -> its zone; -1 where the hour has no minutes (or no zones). 5.2 V10 (B11): [d] runs
         * from the day's end ([end]), so its hour h is clock hour [end] / 60 + h (the 24-hour dial still reads clock hours:
         * 00 to 04 are tonight's with 04:00 set).
         */
        fun hourZones(d: HeartDay?, z: Zones?, end: Int = DayClock.endMin): IntArray {
            val out = IntArray(24) { -1 }
            if (d == null || z == null) return out
            val pm = d.perMinute()
            for (h in 0 until 24) {
                val v = pm.subList((h * 60).coerceAtMost(pm.size), ((h + 1) * 60).coerceAtMost(pm.size)).filterNotNull().sorted()
                if (v.isNotEmpty()) out[DayClock.clockMin(h * 60, end) / 60] = z.zoneOf(v[v.size / 2])
            }
            return out
        }
    }
}

/** The words each surface shows (one place, so the widget, the tile and the float say the same thing). */
/**
 * Round 6 C-149: the widget's sleep ring with the night's hand edit applied (NightEdits, keyed by the day the night ends
 * on, as the Sleep pages and the day lines apply it), never the band's raw times beside a corrected Sleep tab.
 * Round 7 C-149: the ring reads the night SLEEP shows as last night (LastNight.pick on the same band day, day lines
 * [year] and day [today]): the band's night first, else the day line's night that ended [today], so a night SLEEP takes
 * from the day line is never "–" here. [today] null = the day the band's night ended on (its own night).
 */
object WidgetSleep {
    fun of(day: BandDay?, edits: Map<LocalDate, NightEdit>, zone: ZoneId, year: List<DayRec> = emptyList(), today: LocalDate? = null): Sleep? {
        val d = today ?: day?.sleepEnd?.takeIf { day.sleepMin != null && day.sleepStart != null }?.let { DayClock.dayOf(it, zone) } ?: return null
        return LastNight.pick(day, year, d, zone, edits).night?.sleep
    }
}

object SurfText {
    fun clock(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())

    /** "Zone 2 · Easy" for a zone number. */
    fun zoneWords(z: Int?): String? = z?.let { if (it == 0) ZONE_WORDS[0] else "Zone $it · ${ZONE_WORDS[it]}" }

    /** The heart widget and the float: the big number and the line under it. */
    data class Heart(val big: String, val line: String, val zone: Int?, val desc: String)

    fun heart(s: LiveSnap, now: Long, zone: ZoneId = ZoneId.systemDefault()): Heart {
        val live = s.bpmNow(now)
        // 5.2 B9 W5: demo mode's sample says so on every surface (its numbers are made up)
        if (s.sample) {
            if (live == null) return Heart("–", SAMPLE_MAKING, null, "Demo mode: the sample is being made.")
            val h = heart(s.copy(sample = false), now, zone)
            return h.copy(line = "$SAMPLE · ${h.line}", desc = "Sample, made-up numbers. " + h.desc.removeSuffix(" From your band, live."))
        }
        val rest = s.rest?.let { "Resting $it" + (s.restDay?.let { d -> " · ${Fmt.dayMonth(d)}" } ?: "") }
        return if (live != null) {
            val z = zoneWords(s.zone)
            val line = listOfNotNull(z, rest).joinToString(" · ")
            Heart("$live", line, s.zone, "Heart rate $live beats a minute" + (z?.let { ", $it" } ?: "") + ". From your band, live.")
        } else {
            val last = if (s.bpm != null && s.bpmAt != null) "Last ${s.bpm} at ${clock(s.bpmAt, zone)}" else null
            val why = when {
                !s.linked -> "Band not linked"
                else -> "Waiting for a beat"
            }
            val line = listOfNotNull(why, last ?: rest).joinToString(" · ")
            Heart("–", line, null, "No live heart rate. $line.")
        }
    }

    /** The tile's subtitle. */
    fun tile(s: LiveSnap, now: Long): String {
        val live = s.bpmNow(now)
        if (s.sample) return if (live == null) SAMPLE_MAKING else "$SAMPLE · " + tile(s.copy(sample = false), now) // 5.2 B9 W5
        return when {
            s.recording -> "Recording ${TrackMath.clock(s.recordS)}" + (live?.let { " · $it bpm" } ?: "")
            live != null -> "$live bpm" + (s.zone?.takeIf { it > 0 }?.let { " · zone $it" } ?: "")
            s.linked -> "Linked · waiting for a beat"
            else -> "Not linked"
        }
    }

    /** One ring of the Today widget: its fill (0..1, more than 1 = past the target), the value and the words under it. */
    data class Ring(val key: String, val frac: Float?, val value: String, val label: String)

    fun rings(s: LiveSnap, now: Long = s.at, zone: ZoneId = ZoneId.systemDefault()): List<Ring> = ringsOf(s, s.day(zone) != DayClock.dayOfMs(now, zone),
        s.stepsAt?.let { DayClock.dayOfMs(it, zone) == DayClock.dayOfMs(now, zone) } == true)

    /** A ring with no number for today stays empty (an old day's numbers never fill today's rings). */
    private fun ringsOf(s: LiveSnap, stale: Boolean, stepsToday: Boolean): List<Ring> = listOf(
        Ring("steps", s.steps?.takeIf { !stale || stepsToday }?.let { it.toFloat() / s.stepGoal }, s.steps?.takeIf { !stale || stepsToday }?.let { Fmt.count(it) } ?: "–", "steps of ${Fmt.count(s.stepGoal)}"),
        Ring("z2", s.z2?.takeIf { !stale }?.let { it.toFloat() / LiveSnap.Z2_TARGET }, s.z2?.takeIf { !stale }?.let { "$it min" } ?: "–", "active minutes of ${LiveSnap.Z2_TARGET} a day"),
        Ring("sleep", s.sleepMin?.takeIf { !stale }?.let { it.toFloat() / s.sleepNeed.coerceAtLeast(1) }, s.sleepMin?.takeIf { !stale }?.let { Fmt.dur(it) } ?: "–", "asleep of ${Fmt.dur(s.sleepNeed)}"),
    )

    /** The Today widget's lines beside the rings (one per ring, then readiness) and its age line. */
    data class Today(val lines: List<String>, val age: String?, val desc: String)

    fun today(s: LiveSnap, now: Long, zone: ZoneId = ZoneId.systemDefault()): Today {
        val today = DayClock.dayOfMs(now, zone)
        val stale = s.day(zone) != today
        val stepsToday = !stale || s.stepsAt?.let { DayClock.dayOfMs(it, zone) == today } == true
        val steps = if (!stepsToday) "Steps: open Air Live" else s.steps?.let { "${Fmt.count(it)} steps" } ?: "Steps: none synced yet"
        val z2 = if (stale) "Active minutes: open Air Live" else s.z2?.let { "$it active minutes" } ?: "Active minutes: needs zones"
        val sleep = if (stale) "Last night: open Air Live" else s.sleepMin?.let { listOfNotNull("${Fmt.dur(it)} asleep", s.sleepScore?.let { sc -> "score $sc" }).joinToString(" · ") }
            ?: "Last night: no sleep yet"
        val ready = when {
            stale -> "Readiness: open Air Live"
            s.ready == null && s.readyWord == LiveSnap.RATE_FIRST -> "Readiness: rate first" // round 7 P-110
            else -> s.ready?.let { "Readiness $it today" + (s.readyWord?.let { w -> " · $w" } ?: "") } ?: "Readiness: needs 7 nights"
        }
        val age = if (now - s.at > 120_000) {
            "As of ${clock(s.at, zone)}" + (if (stale) " ${Fmt.dayMonth(s.day(zone))}" else "") +
                (s.stepsAt?.takeIf { stepsToday && it > s.at }?.let { " · steps ${clock(it, zone)}" } ?: "")
        } else null
        val lines = listOf(steps, z2, sleep, ready)
        if (s.sample) { // 5.2 B9 W5: the sample's own line in place of an age (it is made for now)
            val words = if (s.bpm == null) SAMPLE_MAKING else "$SAMPLE: made-up numbers"
            return Today(lines, words, "$words. " + lines.joinToString(". ") + ".")
        }
        return Today(lines, age, lines.joinToString(". ") + "." + (age?.let { " $it." } ?: ""))
    }

    /** 5.2 B9 W5: the word on every outside surface while demo mode shows its sample. */
    const val SAMPLE = "Sample"
    const val SAMPLE_MAKING = "Sample · being made"

    /** The bedside screen saver's lines ([sample] = demo mode's made-up beats, said so). */
    fun bedside(bpmNow: Int?, linked: Boolean, since: Long, now: Long, low: Int?, zone: ZoneId = ZoneId.systemDefault(), sample: Boolean = false): Pair<String, String> {
        val heart = when {
            sample && bpmNow == null -> SAMPLE_MAKING
            sample -> "$SAMPLE · $bpmNow bpm"
            bpmNow != null -> "$bpmNow bpm"
            linked -> "Waiting for a beat"
            else -> "Band not linked"
        }
        val mins = ((now - since) / 60_000).toInt().coerceAtLeast(0)
        val night = "Since ${clock(since, zone)} · ${Fmt.dur(mins)}" + (low?.let { " · low $it" } ?: "")
        return heart to night
    }
}

/** When to push a widget, the tile or the stored snapshot (pure: tested). */
class SurfThrottle {
    private var heartKey = ""
    private var heartAt = Long.MIN_VALUE / 2
    private var dayKey = ""
    private var dayAt = Long.MIN_VALUE / 2
    private var tileKey = ""
    private var tileAt = Long.MIN_VALUE / 2
    private var savedKey = ""
    private var savedAt = Long.MIN_VALUE / 2

    /** The heart widget: when its words change, at most every 5 s. */
    fun heart(key: String, now: Long): Boolean = gate(key, now, heartKey, heartAt, HEART_MS) { heartKey = key; heartAt = now }

    /** The Today widget: when its numbers change, at most every 60 s. */
    fun day(key: String, now: Long): Boolean = gate(key, now, dayKey, dayAt, DAY_MS) { dayKey = key; dayAt = now }

    /** The tile: when its subtitle changes, at most every 5 s. */
    fun tile(key: String, now: Long): Boolean = gate(key, now, tileKey, tileAt, HEART_MS) { tileKey = key; tileAt = now }

    /** live.txt: at once when a field other than the bpm changes; a bpm change at most every 30 s. */
    fun save(snap: LiveSnap, now: Long): Boolean {
        val k = snap.dayKey()
        if (k != savedKey || (now - savedAt >= SAVE_MS && snap.bpm != null)) { savedKey = k; savedAt = now; return true }
        return false
    }

    private var off = false

    /**
     * 5.1.3: the phone's screen now. Off = push nothing (nobody sees a widget, the tile or the stored snapshot change with
     * the screen off; each push redrew a bitmap or woke the launcher every 5 s all night). Back on = push at once, then as before.
     */
    fun screen(on: Boolean): Boolean {
        if (!on) { off = true; return false }
        if (off) { off = false; reset() }
        return true
    }

    /** Forget what was pushed (a new widget, a refresh tap): the next call pushes. */
    fun reset() { heartKey = ""; dayKey = ""; tileKey = ""; heartAt = Long.MIN_VALUE / 2; dayAt = Long.MIN_VALUE / 2; tileAt = Long.MIN_VALUE / 2 }

    private inline fun gate(key: String, now: Long, last: String, lastAt: Long, gap: Long, mark: () -> Unit): Boolean {
        if (key == last || now - lastAt < gap) return false
        mark()
        return true
    }

    companion object {
        const val HEART_MS = 5_000L
        const val DAY_MS = 60_000L
        const val SAVE_MS = 30_000L
    }
}

/** H3 and H6: how bright the pulse is [sinceBeatMs] after a beat (1 at the beat, falling off; the resting glow 0.18). */
object PulseShape {
    const val IDLE = 0.18f

    /** The beat clock from the live bpm: ms since the last beat at [now] (beats every 60 000 / bpm ms). */
    fun sinceBeat(now: Long, bpm: Int): Long {
        val period = (60_000L / bpm.coerceIn(25, 240)).coerceAtLeast(1)
        return Math.floorMod(now, period)
    }

    /** C-19: frames run this long after each beat (the swell and most of its fall); then the ring waits for the next beat. */
    const val SWELL_MS = 360L

    /**
     * C-19 (critic round 1): ms to the next wallpaper frame. No reading: 2 s. Battery saver or Remove animations ([still]):
     * once a second, a still ring. Otherwise 30 a second only during the swell after each beat, then nothing until the
     * next beat (was 30 a second the whole time).
     */
    fun nextFrameMs(sinceBeatMs: Long, bpm: Int?, still: Boolean): Long {
        if (bpm == null) return 2_000L
        if (still) return 1_000L
        val period = (60_000L / bpm.coerceIn(25, 240)).coerceAtLeast(1)
        val swell = minOf(SWELL_MS, period / 2)
        return if (sinceBeatMs < swell) 33L else (period - sinceBeatMs).coerceIn(1L, period)
    }

    fun level(sinceBeatMs: Long, bpm: Int?): Float {
        if (bpm == null) return IDLE
        val period = 60_000.0 / bpm.coerceIn(25, 240)
        val t = sinceBeatMs.coerceAtLeast(0) / period
        // a sharp rise then a soft fall over about 40 % of the beat; stays at the glow floor between beats
        return (IDLE + (1 - IDLE) * exp(-t * 7.0)).toFloat().coerceIn(IDLE, 1f)
    }
}

/** H5: the screen saver's text moves a little each minute so nothing burns in (a 5 x 5 walk, ±[MAX] px). */
object BurnShift {
    const val MAX = 12

    fun at(minute: Long): Pair<Int, Int> {
        val steps = listOf(0, 6, 12, 6, 0, -6, -12, -6)
        val i = Math.floorMod(minute, steps.size.toLong()).toInt()
        val j = Math.floorMod(minute / steps.size, steps.size.toLong()).toInt()
        return steps[i] to steps[(j + 2) % steps.size]
    }
}

/** H5: the night so far from the live beats the screen saver saw: per-minute averages, their low, the start. */
class NightSoFar(val since: Long) {
    private val sums = LinkedHashMap<Long, IntArray>()

    fun add(now: Long, bpm: Int) {
        val m = (now - since) / 60_000
        val a = sums.getOrPut(m) { IntArray(2) }
        a[0] += bpm; a[1]++
    }

    /** The lowest minute average of the minutes with at least 10 readings (null before the first). */
    fun low(): Int? = sums.values.filter { it[1] >= 10 }.minOfOrNull { (it[0].toDouble() / it[1]).roundToInt() }

    fun minutes(): Int = sums.size
}

/** H17 and H8: what an outside action does and which screen it opens (pure: tested). */
object SurfOpen {
    enum class Do { RECORD, SESSION, BREATHE, MARK, LINK, NONE }

    data class Plan(val what: Do, val tab: Int, val screen: String?, val arg: String = "", val toast: String? = null)

    /** [lastTag] = the session tag used last (SessionTest.PREF_TAG); null = open the session screen to pick one. */
    fun plan(action: String?, data: Uri?, recording: Boolean, lastTag: String?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Plan? = when (action) {
        OutActions.RECORD -> Plan(Do.RECORD, 2, "record", toast = if (recording) "Recording stopped" else "Recording started")
        OutActions.SESSION -> if (lastTag != null) Plan(Do.SESSION, 1, "test:session", lastTag, "Session started: $lastTag") else Plan(Do.NONE, 1, "test:session")
        OutActions.BREATHE -> Plan(Do.BREATHE, 1, "test:breathe")
        OutActions.MARK -> Plan(Do.MARK, 1, "live", toast = "Marker at ${SurfText.clock(now, zone)} on the heart graph")
        OutActions.CONNECT -> Plan(Do.LINK, 0, null)
        OutActions.SCREEN -> screenOf(data)?.let { (t, id) -> Plan(Do.NONE, t, id) }
        else -> null
    }

    /** airlive://screen?tab=1&id=live (what a widget's tap carries). */
    fun screenUri(tab: Int, id: String?): String = "airlive://screen?tab=$tab" + (id?.let { "&id=$it" } ?: "")

    fun screenOf(data: Uri?): Pair<Int, String?>? = data?.toString()?.let(::screenOf)

    fun screenOf(u: String): Pair<Int, String?>? {
        if (!u.startsWith("airlive://screen")) return null
        val q = u.substringAfter('?', "").split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val tab = q["tab"]?.toIntOrNull()?.takeIf { it in 0..4 } ?: return null
        return tab to q["id"]?.takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c in "-:_/" } }
    }
}

/** The surfaces' live state (what the in-app rows show), read from the phone every 15 s and on Refresh. */
data class SurfUi(
    val stamp: Long = 0L,
    val heartWidgets: Int = 0,
    val todayWidgets: Int = 0,
    /** Air Live is the live wallpaper now. */
    val wallpaperOn: Boolean = false,
    /** This phone can show picture-in-picture, and Air Live is allowed to. */
    val pipOk: Boolean = true,
    val pipAllowed: Boolean = true,
    /** The launcher can pin a widget from the app (Android 8+, most launchers). */
    val pinOk: Boolean = false,
    /** Android 13+: the app can offer the tile with one tap. */
    val tileAsk: Boolean = false,
    /** The floating heart is open now; the bedside screen saver is showing now. */
    val floating: Boolean = false,
    val dreaming: Boolean = false,
    /** 5.2 B9 H6: the floating heart over other apps shows now; Android lets Air Live display over other apps. */
    val overlay: Boolean = false,
    val overlayOk: Boolean = false,
)

sealed interface SurfCmd {
    /** Redraw every widget and the tile now, and read the phone's surfaces again. */
    data object Refresh : SurfCmd
    /** The floating heart opened or closed (FloatActivity), the screen saver started or stopped (BedsideDream). */
    data class Floating(val on: Boolean) : SurfCmd
    data class Dreaming(val on: Boolean) : SurfCmd
    /** 5.2 B9 H6: the floating heart over other apps showed or closed (FloatOverlay). */
    data class Overlay(val on: Boolean) : SurfCmd
}

/**
 * 5.2 B9 H6: where the floating heart sits over other apps (pure: tested). A square of [SIZE_DP]; the first time near the
 * top right, then where it was last dropped, always kept whole on the screen.
 */
object FloatPlace {
    const val KEY = "h6.at"
    const val SIZE_DP = 140

    /** The first place: [MARGIN_DP] in from the right edge, a fifth of the way down (clear of the status bar). */
    const val MARGIN_DP = 12

    fun start(w: Int, h: Int, size: Int, margin: Int): Pair<Int, Int> = clamp(w - size - margin, h / 5, w, h, size)

    /** Inside a [w] x [h] screen. */
    fun clamp(x: Int, y: Int, w: Int, h: Int, size: Int): Pair<Int, Int> = x.coerceIn(0, maxOf(0, w - size)) to y.coerceIn(0, maxOf(0, h - size))

    fun text(x: Int, y: Int): String = "$x,$y"

    fun parse(v: String?): Pair<Int, Int>? {
        val p = v?.split(',')?.takeIf { it.size == 2 } ?: return null
        val x = p[0].trim().toIntOrNull() ?: return null
        val y = p[1].trim().toIntOrNull() ?: return null
        return x to y
    }
}

/** 5.2 B9 W5: what the outside surfaces show while demo mode is on (the sample made by DemoHold, never a reading). */
object DemoSurf {
    /** [b]'s state at [now] (the same numbers the app's screens show in demo mode), marked Sample; a bare Sample while it is made. */
    fun snap(b: DemoBuilt?, now: Long, zone: ZoneId = ZoneId.systemDefault()): LiveSnap =
        b?.let { LiveSnap.shown(it.ui, now, zone).copy(sample = true) } ?: LiveSnap(now, sample = true)

    /** The glue: the sample held now; a process that has none yet (a widget, the tile, the wallpaper with the app closed) starts making it. */
    fun now(now: Long = System.currentTimeMillis()): LiveSnap {
        val b = DemoHold.built
        if (b == null) try { DemoHold.ensure(android.os.Build.VERSION.SDK_INT) } catch (_: Exception) {}
        return snap(b, now)
    }

    /** The state the floating heart draws while demo mode is on (empty while the sample is made). */
    fun ui(): UiState = DemoHold.built?.ui ?: UiState().also { try { DemoHold.ensure(android.os.Build.VERSION.SDK_INT) } catch (_: Exception) {} }
}

/** The surfaces' part: builds the snapshot each second and pushes what changed. */
object Surfaces : OutPart {
    private var app: Context? = null
    private val throttle = SurfThrottle()
    private var lastUiRead = 0L
    private var wasLit = true

    /** The newest snapshot (the stored one until the app's first tick). */
    @Volatile var snap: LiveSnap? = null
        private set

    override fun init(app: Context) {
        this.app = app
        snap = try { LiveSnap.parse(liveFile(app).takeIf { it.exists() }?.zText()) } catch (_: Exception) { null }
        // round 5 C-124: the floating heart the user left on comes back after Android ended the process (its window is the main thread's);
        // round 6 C-130: only with the screen on and unlocked, else at the next unlock (FloatOverlay.restore, watchUnlock)
        if (Out.pref(FloatOverlay.WANT) == "1") {
            try { FloatOverlay.watchUnlock(app) } catch (_: Throwable) {}
            try { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ try { FloatOverlay.restore(app) } catch (_: Exception) {} }, 3_000L) } catch (_: Throwable) {}
        }
    }

    fun liveFile(ctx: Context): File = File(File(ctx.filesDir, "outside").apply { mkdirs() }, "live.txt")

    /** Keep a snapshot made outside the tick (the Today widget's background steps read). */
    fun store(ctx: Context, s: LiveSnap) {
        snap = s
        try { liveFile(ctx).zWrite(s.line()) } catch (_: Exception) {}
    }

    /** The snapshot now: the app's state when the engine runs, else the stored one. Round 7 C-130: with Air Live off
     *  screen, the stored steps of the same lived day when they are higher (LiveSnap.keepingSteps). */
    fun current(now: Long = System.currentTimeMillis()): LiveSnap? = if (Demo.active) DemoSurf.now(now) // 5.2 W5: the sample in demo mode, never the stored real one
        else Engine.peek()?.let { e -> LiveSnap.of(e.ui, now).keepingSteps(snap, e.isVisible(), ZoneId.systemDefault()) } ?: snap

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        val demo = Demo.active
        // 5.2 B9 W5: demo mode shows the sample outside too; it is never kept in live.txt nor taken for the real snapshot
        // round 7 C-130: off screen (the floating heart's hold) the widget's newer stored steps for the day are kept
        val sn = if (demo) DemoSurf.now(now) else LiveSnap.of(s, now).keepingSteps(snap, Engine.peek()?.isVisible() == true, ZoneId.systemDefault())
        // 5.1.3: with the screen off no widget, tile, live.txt or phone-row work (live.txt is read only at a process start,
        // for the widgets and the wallpaper; the first tick with the screen on writes it and pushes everything once)
        val lit = throttle.screen(SurfAndroid.screenOn(a))
        // round 4 C-100: the floating heart's hold follows the screen (released when it goes off)
        if (lit != wasLit) { wasLit = lit; if (Out.state.surf.floating || Out.state.surf.overlay) Out.recheck() }
        if (!demo) {
            snap = sn
            if (lit && throttle.save(sn, now)) try { liveFile(a).zWrite(sn.line()) } catch (_: Exception) {}
        }
        if (!lit) return
        val st = Out.state.surf
        val h = SurfText.heart(sn, now)
        if (st.heartWidgets > 0 && throttle.heart(h.big + h.line + h.zone, now)) SurfAndroid.pushHeart(a, sn, now)
        if (st.todayWidgets > 0 && throttle.day(sn.dayKey(), now)) SurfAndroid.pushToday(a, sn, now)
        if (throttle.tile(SurfText.tile(sn, now), now)) SurfAndroid.pokeTile(a)
        if (now - lastUiRead > 15_000) { lastUiRead = now; readPhone(a) }
    }

    /** The floating heart and the bedside screen saver need the band link and the tick while they show. */
    override fun holds(s: UiState): String? {
        val st = Out.state.surf
        return surfHolds(st.floating, st.overlay, st.dreaming, app?.let { SurfAndroid.screenOn(it) } ?: true)
    }

    /**
     * Round 4 C-100 (under 1 % of their battery an hour, user ask, 15 Dec): the floating heart holds the record service and the
     * tick only while the screen is on; with the screen off nobody sees it, so it lets go of those, and the screen coming on
     * takes them again (Pwr's screen receiver and the tick both call Out.recheck). Round 5 (C-100 overlay): the band link
     * itself stays, at its low-power pace with the band's heart rate notifications (about 1 a second), as for any linked
     * band with no Air Live screen open; the power log counts it under the band link. The bedside screen saver shows with
     * the screen on by itself.
     */
    internal fun surfHolds(floating: Boolean, overlay: Boolean, dreaming: Boolean, screenOn: Boolean): String? =
        listOfNotNull(if ((floating || overlay) && screenOn) "Floating heart rate" else null, if (dreaming) "Bedside screen saver" else null)
            .takeIf { it.isNotEmpty() }?.joinToString(" · ")

    override fun stopHolds() {
        if (Out.state.surf.floating) SurfAndroid.closeFloat()
        if (Out.state.surf.overlay) app?.let { FloatOverlay.hide(it) }
        Out.set { it.copy(surf = it.surf.copy(floating = false, dreaming = false, overlay = false)) }
    }

    override fun cmd(c: OutCmd) {
        val sc = (c as? OutCmd.Surf)?.c ?: return
        val a = app ?: return
        when (sc) {
            SurfCmd.Refresh -> {
                throttle.reset()
                readPhone(a)
                val now = System.currentTimeMillis()
                current(now)?.let { sn -> SurfAndroid.pushHeart(a, sn, now); SurfAndroid.pushToday(a, sn, now) }
                SurfAndroid.pokeTile(a)
            }
            is SurfCmd.Floating -> Out.set { it.copy(surf = it.surf.copy(floating = sc.on)) }
            is SurfCmd.Dreaming -> Out.set { it.copy(surf = it.surf.copy(dreaming = sc.on)) }
            is SurfCmd.Overlay -> Out.set { it.copy(surf = it.surf.copy(overlay = sc.on)) }
        }
    }

    override fun open(app: Context, action: String?, data: Uri?): Boolean {
        val e = Engine.get(app)
        val p = SurfOpen.plan(action, data, e.ui.recording, e.ui.lab.prefs[SessionTest.PREF_TAG], System.currentTimeMillis()) ?: return false
        when (p.what) {
            SurfOpen.Do.RECORD -> e.toggleRecord()
            SurfOpen.Do.SESSION -> if (!(e.ui.lab.running)) e.lab(LabCmd.Start("session", p.arg))
            SurfOpen.Do.BREATHE -> if (!(e.ui.lab.running)) e.lab(LabCmd.Start("breathe"))
            SurfOpen.Do.MARK -> e.note(NoteCmd.Put(HrNote(System.currentTimeMillis() / 60_000 * 60_000, NoteKind.CUSTOM, "Marker")))
            SurfOpen.Do.LINK -> e.linkNow(user = true)
            SurfOpen.Do.NONE -> {}
        }
        e.goScreen(p.tab, p.screen)
        p.toast?.let { SurfAndroid.toast(app, it) }
        return true
    }

    /** Count the placed widgets, see whether the wallpaper is Air Live's and what this phone allows. */
    private fun readPhone(a: Context) {
        val u = SurfAndroid.read(a)
        // 5.2 B9 H6: "Display over other apps" switched off while it showed: Android took the window away, so close ours too
        if (Out.state.surf.overlay && !u.overlayOk) FloatOverlay.hide(a)
        Out.set { it.copy(surf = u.copy(floating = it.surf.floating, dreaming = it.surf.dreaming, overlay = FloatOverlay.shown, stamp = System.currentTimeMillis())) }
    }

    /** A new widget was placed (its provider's onUpdate): push it at once. */
    fun widgetsChanged() {
        throttle.reset()
        app?.let { readPhone(it) }
    }

}

/**
 * Round 6 C-130 (battery rule: under 1 % an hour by itself): when the floating heart the user left on may come back after a
 * process start. Only when the user can see it: wanted, not up already, allowed, the screen on and the phone unlocked. A start
 * at night (a widget's update, an alarm, an activity change, boot) brings neither the window nor the band link back.
 */
object FloatRestore {
    fun now(want: Boolean, shown: Boolean, allowed: Boolean, screenOn: Boolean, locked: Boolean): Boolean =
        want && !shown && allowed && screenOn && !locked
}
