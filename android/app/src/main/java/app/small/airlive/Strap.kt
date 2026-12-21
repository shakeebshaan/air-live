package app.small.airlive

import android.content.Context
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.11 fork S: I3 an external heart strap or arm band speaking the standard Bluetooth Heart Rate service (paired by
 * you; it sends the gap between each beat), and O7 your best breathing pace (it needs unsmoothed beats: the band's when the
 * A20 check shows no smoothing, else a strap's). The strap is read by StrapAndroid.kt ([StrapLink]); its packets reach a
 * running test through [Lab.onStrap]. Strap values are labelled "Strap live" and never go into the band's numbers. Kept in
 * filesDir/strap (the paired strap) and lab.csv (the results).
 */

// ---------------------------------------------------------------- the strap's state

/** One beat gap from the strap: [t] = when the beat ended (epoch ms), [ms] = the gap. */
data class StrapBeat(val t: Long, val ms: Int)

/** The strap you paired. */
data class StrapDev(val address: String, val name: String)

/** A heart rate sensor seen in a scan. */
data class StrapSeen(val address: String, val name: String, val rssi: Int)

/** True-beat HRV now: RMSSD (ms) of the kept gaps, gaps kept, gaps dropped as artefacts. */
data class StrapHrv(val rmssd: Double, val used: Int, val dropped: Int)

/** Band against strap: seconds compared, the mean absolute difference (bpm), the share of seconds within 5 bpm (%). */
data class AgreeSum(val seconds: Int, val meanDiff: Double, val within: Double)

data class StrapUi(
    val ready: Boolean = false,
    val paired: StrapDev? = null,
    /** The strap's Bluetooth link is up. */
    val linked: Boolean = false,
    val connecting: Boolean = false,
    val bpm: Int? = null,
    /** The strap's skin contact, when it reports it. */
    val contact: Boolean? = null,
    /** When the last packet came (epoch ms; 0 = none this link). */
    val at: Long = 0L,
    /** The last 120 s of beat gaps, oldest first. */
    val beats: List<StrapBeat> = emptyList(),
    /** The standard Battery Level, read once a link (%). */
    val battery: Int? = null,
    val scanning: Boolean = false,
    val found: List<StrapSeen> = emptyList(),
    /** What went wrong or needs you (no Bluetooth permission, Bluetooth off, nothing found); null = nothing. */
    val status: String? = null,
    /** Band against strap: running since (epoch ms; 0 = not running), and the sum so far or of the last run. */
    val compareFrom: Long = 0L,
    val agree: AgreeSum? = null,
)

sealed interface StrapCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/strap: drop this part's live state. */
    data object Cleared : StrapCmd
    data object Scan : StrapCmd
    data object StopScan : StrapCmd
    data class PairWith(val f: StrapSeen) : StrapCmd
    data object Forget : StrapCmd
    data object CompareStart : StrapCmd
    data object CompareStop : StrapCmd
}

// ---------------------------------------------------------------- the strap's arithmetic

object Strap {
    /** Beat gaps kept on screen. */
    const val KEEP_MS = 120_000L
    /** HRV now uses the last minute of gaps. */
    const val HRV_MS = 60_000L
    /** A reading older than this is not "now". */
    const val STALE_MS = 5_000L
    /** HRV now needs this many successive differences between kept gaps. */
    const val MIN_DIFFS = 30
    /** A gap is plausible between these (30 to 200 bpm). */
    const val GAP_MIN = 300
    const val GAP_MAX = 2_000
    /** A gap more than this share off the median of the 5 around it is an artefact (a missed or extra beat). */
    const val ARTEFACT = 0.20
    /** Band against strap: within this many bpm counts as agreeing; kept from [AGREE_MIN_S] seconds; ends by itself at [AGREE_MAX_S]. */
    const val WITHIN = 5
    const val AGREE_MIN_S = 120
    const val AGREE_MAX_S = 1_800
    const val AGREE_KEY = "lab.strapAgree"
    const val FILE = "strap.json"

    private val ADDRESS = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

    /** Beat times from one packet: the last gap ends at [t], each earlier one ends where the next began. */
    fun beats(t: Long, rr: List<Int>): List<StrapBeat> {
        var end = t
        val out = ArrayList<StrapBeat>(rr.size)
        for (i in rr.indices.reversed()) {
            out += StrapBeat(end, rr[i])
            end -= rr[i]
        }
        return out.reversed()
    }

    /** A packet's beats added, those older than [KEEP_MS] before [t] dropped. */
    fun keep(old: List<StrapBeat>, t: Long, rr: List<Int>): List<StrapBeat> =
        (old + beats(t, rr)).filter { it.t > t - KEEP_MS }

    /** The state after a packet (bpm out of 25-240 is not shown). */
    fun onPacket(u: StrapUi, t: Long, bpm: Int, contact: Boolean?, rr: List<Int>): StrapUi =
        u.copy(linked = true, connecting = false, bpm = bpm.takeIf { it in 25..240 }, contact = contact, at = t, beats = keep(u.beats, t, rr))

    /** A fresh reading from a linked strap (within [STALE_MS]). */
    fun live(u: StrapUi, now: Long): Boolean = u.linked && u.bpm != null && u.at != 0L && now - u.at in 0..STALE_MS

    /**
     * Which gaps are kept: a gap must be plausible ([GAP_MIN] to [GAP_MAX] ms) and within [ARTEFACT] of the median of the up
     * to 5 gaps around it (itself in the middle, 2 before, 2 after). True = kept.
     */
    fun clean(gaps: List<Int>): BooleanArray {
        val n = gaps.size
        val keep = BooleanArray(n)
        for (i in 0 until n) {
            val g = gaps[i]
            if (g !in GAP_MIN..GAP_MAX) continue
            val w = (max(0, i - 2)..minOf(n - 1, i + 2)).map { gaps[it] }.sorted()
            val med = if (w.size % 2 == 1) w[w.size / 2].toDouble() else (w[w.size / 2 - 1] + w[w.size / 2]) / 2.0
            keep[i] = abs(g - med) <= ARTEFACT * med
        }
        return keep
    }

    /** RMSSD: the root of the mean squared difference between successive kept gaps (a difference across a dropped gap is not used). */
    fun rmssd(gaps: List<Int>): StrapHrv? {
        val k = clean(gaps)
        var sum = 0.0
        var n = 0
        for (i in 1 until gaps.size) if (k[i] && k[i - 1]) {
            val d = (gaps[i] - gaps[i - 1]).toDouble()
            sum += d * d
            n++
        }
        if (n < MIN_DIFFS) return null
        val used = k.count { it }
        return StrapHrv(sqrt(sum / n), used, gaps.size - used)
    }

    /** HRV now: the last minute of beat gaps up to [now]. */
    fun hrvNow(beats: List<StrapBeat>, now: Long): StrapHrv? =
        rmssd(beats.filter { it.t > now - HRV_MS && it.t <= now }.map { it.ms })

    /** How many beat gaps the last minute holds (the "needs 31" line). */
    fun gapsNow(beats: List<StrapBeat>, now: Long): Int = beats.count { it.t > now - HRV_MS && it.t <= now }

    /** The band's own device is never offered as a strap (its saved address, or a Fitbit name). */
    fun isBand(f: StrapSeen, bandAddress: String?): Boolean =
        (bandAddress != null && f.address.equals(bandAddress, ignoreCase = true)) || f.name.contains("fitbit", ignoreCase = true)

    /** A scan result added to the list (strongest signal first), unless it is the band or the strap already paired. */
    fun addFound(list: List<StrapSeen>, f: StrapSeen, bandAddress: String?, pairedAddress: String?): List<StrapSeen> {
        if (isBand(f, bandAddress) || f.address.equals(pairedAddress, ignoreCase = true)) return list
        return (list.filterNot { it.address == f.address } + f).sortedByDescending { it.rssi }
    }

    fun devText(d: StrapDev): String = Json.write(jObj("address" to jStr(d.address), "name" to jStr(d.name)))

    fun parseDev(s: String): StrapDev? = try {
        val o = Json.parse(s) as? J.Obj
        val a = o?.str("address")
        if (a == null || !ADDRESS.matches(a)) null else StrapDev(a.uppercase(), o.str("name")?.takeIf { it.isNotBlank() } ?: "Heart strap")
    } catch (_: Exception) {
        null
    }

    /** Band against strap's kept result: from [AGREE_MIN_S] seconds compared. */
    fun keepResult(now: Long, sum: AgreeSum?): LabResult? = sum?.takeIf { it.seconds >= AGREE_MIN_S }?.let {
        LabResult(now, AGREE_KEY, (it.within * 10).roundToInt() / 10.0, "mean difference ${Fmt.num(it.meanDiff, 1)} bpm; ${it.seconds} seconds compared")
    }

    /** "Linked · 64 bpm · battery 80 %", "Paired · links while Air Live is open". */
    fun stateLine(u: StrapUi, now: Long): String = when {
        u.paired == null -> "Not paired"
        live(u, now) -> listOfNotNull("Linked", u.bpm?.let { "$it bpm" }, if (u.contact == false) "no skin contact" else null, u.battery?.let { "battery $it %" }).joinToString(" · ")
        u.linked -> "Linked · waiting for a reading" + (if (u.contact == false) " · no skin contact" else "")
        u.connecting -> "Linking…"
        else -> "Paired · links while Air Live is open"
    }
}

/**
 * Band against strap, second by second: the band's reading of each second set against the strap's in the same second (or
 * the one either side when that second has none). Pure: the part feeds it from both links.
 */
class AgreeCounter {
    private val band = HashMap<Long, Int>()
    private val strap = HashMap<Long, Int>()

    fun band(t: Long, bpm: Int) { if (bpm in 25..240) band[t / 1000] = bpm }
    fun strap(t: Long, bpm: Int) { if (bpm in 25..240) strap[t / 1000] = bpm }

    fun sum(): AgreeSum? {
        val diffs = ArrayList<Int>()
        for ((sec, b) in band) {
            val s = strap[sec] ?: strap[sec - 1] ?: strap[sec + 1] ?: continue
            diffs += abs(b - s)
        }
        if (diffs.isEmpty()) return null
        return AgreeSum(diffs.size, diffs.average(), diffs.count { it <= Strap.WITHIN } * 100.0 / diffs.size)
    }
}

// ---------------------------------------------------------------- O7 your best breathing pace

/** Where O7's beats come from. */
enum class PaceSrc(val words: String) { STRAP("the strap's beat gaps"), BAND("the band's live readings") }

object Pace {
    /** The paces tried, fastest first, in breaths a minute. */
    val PACES = listOf(7.0, 6.5, 6.0, 5.5, 5.0, 4.5)
    const val PACE_S = 120
    val TOTAL_S = PACE_S * PACES.size
    /** A20's line: the band sends the same value again in half its readings or more = smoothed (SmoothRun.smoothed). */
    const val SMOOTH_PCT = 50.0
    /** A breath counts with this many readings inside it. */
    const val MIN_SAMPLES = 3
    const val KEY = "lab.bestPace"

    sealed interface Source {
        data class Use(val src: PaceSrc) : Source
        /** A20 never run and no strap. */
        data object NoCheck : Source
        /** A20 says the band smooths and no strap. */
        data object Smoothed : Source
    }

    /** A strap with a fresh reading wins; else the band only when its last A20 check ([lastRepeatPct]) is under 50 % repeats. */
    fun source(strapLive: Boolean, lastRepeatPct: Double?): Source = when {
        strapLive -> Source.Use(PaceSrc.STRAP)
        lastRepeatPct == null -> Source.NoCheck
        lastRepeatPct < SMOOTH_PCT -> Source.Use(PaceSrc.BAND)
        else -> Source.Smoothed
    }

    fun cycleS(pace: Double): Double = 60.0 / pace

    /** Breaths in pace [i]'s 2 minutes (14, 13, 12, 11, 10, 9). */
    fun count(i: Int): Int = (PACE_S * PACES[i] / 60.0).roundToInt()

    /** Breath [k] of pace [i]: its start and end, seconds from the test's start. */
    fun breath(i: Int, k: Int): Pair<Double, Double> {
        val c = cycleS(PACES[i])
        val s0 = i * PACE_S.toDouble()
        return (s0 + k * c) to (s0 + (k + 1) * c)
    }

    /**
     * The swing of each counted breath of pace [i] (the first breath is left out: settling): the highest minus the lowest
     * heart rate inside the breath; null = fewer than [MIN_SAMPLES] readings in it. [samples] = (seconds from the start, bpm).
     */
    fun swings(samples: List<Pair<Double, Double>>, i: Int): List<Double?> =
        (1 until count(i)).map { k ->
            val (a, b) = breath(i, k)
            val v = samples.filter { it.first >= a && it.first < b }.map { it.second }
            if (v.size < MIN_SAMPLES) null else v.max() - v.min()
        }

    /** A pace's average swing: from half its counted breaths or more, else null. */
    fun average(sw: List<Double?>): Double? {
        val ok = sw.filterNotNull()
        return if (ok.isEmpty() || ok.size * 2 < sw.size) null else ok.average()
    }

    /** The widest average swing (to 0.1 bpm); a tie goes to the slower pace. Null unless every pace has its average. */
    fun best(avg: List<Double?>): Int? {
        if (avg.size != PACES.size || avg.any { it == null }) return null
        val r = avg.map { (it!! * 10).roundToInt() }
        val top = r.max()
        return r.indices.filter { r[it] == top }.max()
    }

    /** "6", "5.5" */
    fun word(pace: Double): String = if (abs(pace - pace.roundToInt()) < 0.01) "${pace.roundToInt()}" else Fmt.num(pace, 1)

    /** The heart rate of each strap beat (60000 / gap) at its time, artefacts dropped. */
    fun strapSamples(beats: List<StrapBeat>, t0: Long): List<Pair<Double, Double>> {
        val k = Strap.clean(beats.map { it.ms })
        return beats.indices.filter { k[it] }.map { (beats[it].t - t0) / 1000.0 to 60_000.0 / beats[it].ms }
    }
}

/** O7's state: the pace now, the average swing of each pace done, the best one when all six are in. */
data class PaceRun(
    override val kind: String = "pace",
    val t0: Long = 0L,
    val secs: Int = 0,
    val total: Int = Pace.TOTAL_S,
    val src: PaceSrc = PaceSrc.BAND,
    val bpm: Int? = null,
    /** The pace now (index into [Pace.PACES]). */
    val idx: Int = 0,
    /** Each pace's average swing (bpm); null = not reached yet or too few readings. */
    val avg: List<Double?> = List(Pace.PACES.size) { null },
    /** Breaths with a swing, per pace. */
    val counted: List<Int> = List(Pace.PACES.size) { 0 },
    /** The current pace's heart line (running) or the best pace's (done), one value a second (the highest in it). */
    val trace: List<Int?> = emptyList(),
    val best: Int? = null,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun {
    val pace: Double get() = Pace.PACES[idx]
    val inPace: Int get() = secs - idx * Pace.PACE_S
}

/** O7: six paces of 2 minutes, breath by breath. [arg] = "strap" or "band" (the screen picks it from [Pace.source]). */
class PaceTest(private val env: LabEnv, arg: String) : LabTest {
    override val kind = "pace"
    private val src = if (arg == "strap") PaceSrc.STRAP else PaceSrc.BAND
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var stopped = false
    private var lastCue = -1
    private var lastPace = 0
    private var bpm: Int? = null
    private val reads = ArrayList<Pair<Long, Int>>()
    private val beats = ArrayList<StrapBeat>()
    override val done: Boolean get() = started && (stopped || now - t0 >= Pace.TOTAL_S * 1000L)

    override fun start(t: Long) { started = true; t0 = t; now = t; cue() }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (src == PaceSrc.BAND && bpm in 25..240) { reads += t to bpm; this.bpm = bpm }
        cue()
    }

    override fun onStrap(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (src == PaceSrc.STRAP) {
            beats += Strap.beats(t, rr).filter { it.t >= t0 }
            if (bpm in 25..240) this.bpm = bpm
        }
        cue()
    }

    override fun onTick(t: Long) { now = max(now, t); cue() }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    private fun secs(): Int = ((now - t0) / 1000).toInt().coerceIn(0, Pace.TOTAL_S)
    private fun idx(s: Int): Int = (s / Pace.PACE_S).coerceAtMost(Pace.PACES.size - 1)

    /** A soft tick as each breath in starts, a chime at each new pace and at the end (with Sounds on). */
    private fun cue() {
        if (!started) return
        if (done) { if (lastCue != -2) { lastCue = -2; env.sound(UiSound.CHIME) }; return }
        val el = (now - t0) / 1000.0
        val i = idx(el.toInt())
        val k = ((el - i * Pace.PACE_S) / Pace.cycleS(Pace.PACES[i])).toInt()
        val id = i * 100 + k
        if (id != lastCue) {
            lastCue = id
            if (i != lastPace) { lastPace = i; env.sound(UiSound.CHIME) } else env.sound(UiSound.TICK)
        }
    }

    private fun samples(): List<Pair<Double, Double>> = when (src) {
        PaceSrc.BAND -> reads.map { (it.first - t0) / 1000.0 to it.second.toDouble() }
        PaceSrc.STRAP -> Pace.strapSamples(beats, t0)
    }

    /** One value a second (the highest in it) over pace [i]'s 2 minutes, up to [upTo] seconds from the start. */
    private fun trace(sm: List<Pair<Double, Double>>, i: Int, upTo: Int): List<Int?> {
        val from = i * Pace.PACE_S
        val n = (upTo - from).coerceIn(0, Pace.PACE_S)
        val out = arrayOfNulls<Int>(n)
        for ((s, v) in sm) {
            val k = (s - from).toInt()
            if (s >= from && k in 0 until n) out[k] = max(out[k] ?: 0, v.roundToInt())
        }
        return out.toList()
    }

    override fun view(): PaceRun {
        val s = secs()
        val sm = samples()
        val finished = if (done && !stopped) Pace.PACES.size else s / Pace.PACE_S
        val sw = Pace.PACES.indices.map { i -> if (i < finished) Pace.swings(sm, i) else null }
        val avg = sw.map { it?.let(Pace::average) }
        val counted = sw.map { l -> l?.count { it != null } ?: 0 }
        val full = done && s >= Pace.TOTAL_S
        val best = if (full) Pace.best(avg) else null
        val i = if (done) (best ?: idx(s)) else idx(s)
        val problem = when {
            !done -> null
            !full -> "Stopped before the last pace: nothing kept. All six paces are needed to compare them."
            best == null -> "Too few readings at " + Pace.PACES.indices.filter { avg[it] == null }.joinToString(", ") { Pace.word(Pace.PACES[it]) } +
                " breaths a minute: nothing kept. Keep the " + (if (src == PaceSrc.STRAP) "strap" else "band") + " on and linked, and try again."
            else -> null
        }
        return PaceRun(
            t0 = t0, secs = s, src = src, bpm = bpm, idx = i, avg = avg, counted = counted,
            trace = trace(sm, i, if (done) Pace.TOTAL_S else s), best = best, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        val b = v.best ?: return emptyList()
        if (v.problem != null) return emptyList()
        val swings = Pace.PACES.indices.joinToString("; ") { "${Pace.word(Pace.PACES[it])} a minute ${Fmt.num(v.avg[it] ?: 0.0, 1)} bpm" }
        return listOf(LabResult(env.now(), Pace.KEY, Pace.PACES[b], "swing $swings; from ${src.words}"))
    }
}

// ---------------------------------------------------------------- the registry rows

/** Which class runs O7 (listed in Heart tests > Checks); [BAND] = need the band's live heart rate. */
object StrapTests {
    val KINDS: List<LabKind> = listOf(
        LabKind("pace", "O7", "Your best breathing pace", "Two minutes each at 7 down to 4.5 breaths a minute: the pace where your heart swings widest", "12 minutes · band, or a strap", Pace.KEY),
    )
    val IDS: Set<String> get() = KINDS.map { it.id }.toSet()
    /** Empty: O7 runs on the band's live beats or a strap's, so its screen decides (LabFrame `blocked`), not [Lab]. */
    val BAND: Set<String> = emptySet()

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "pace" -> PaceTest(env, arg)
        else -> null
    }
}

/** O7 and I3's kept numbers (each with a history). */
object StrapMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef(Pace.KEY, "Best breathing pace", "breaths/min", Fam.BODY, null, "the pace, of 7, 6.5, 6, 5.5, 5 and 4.5 breaths a minute for 2 minutes each, at which your heart rate rose and fell most within each breath", 1, lab = true),
        SeriesDef(Strap.AGREE_KEY, "Band against strap", "%", Fam.BODY, true, "the share of seconds the band's heart rate was within 5 bpm of a paired strap's, while both were linked", 1, lab = true),
    )
    /** Keys whose day value (history) is the day's average / highest / lowest result instead of the day's last ([LabMetrics.byDay]). */
    val AVG: Set<String> = emptySet()
    val BEST_HIGH: Set<String> = emptySet()
    val BEST_LOW: Set<String> = emptySet()
}

object StrapText {
    const val PRIVACY = "External heart strap (4.11): the strap you pair is remembered by its Bluetooth address and name in the " +
        "app's private storage (filesDir/strap) until you forget it or use Delete all history. Its heart rate and beat gaps are read over " +
        "Bluetooth while Air Live is open and held only in memory (the last 2 minutes); what is kept are the results you choose " +
        "to keep: your best breathing pace and band against strap, with the other test results, until you delete them. Nothing " +
        "of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "A chest strap or arm band you pair yourself" to "a second heart sensor you pair yourself, and what it shows",
    )
    val NUMS: List<Num> = listOf(
        Num("bestPace", Src.WORKED, listOf("The breathing pace at which your heart rate rose and fell most"),
            "Not a measure of fitness or health: the pace, of the six tried, at which your heart rose and fell most within each breath.",
            "One try moves with posture, coffee, a busy mind and how evenly you breathed; the band's readings are coarser than a strap's beat gaps.",
            keys = listOf("Best breathing pace")),
        Num("strapHrv", Src.STRAP, listOf("How much the gap between your beats changes from one beat to the next"),
            "Not the band's HRV from the night: a minute of the strap's beat gaps, read now, so it moves with breathing, posture and talking.",
            "A loose or dry strap adds false beats; gaps more than 20 % off their neighbours are dropped, and a minute with too few is not shown.",
            keys = listOf("HRV now")),
        Num("strapAgree", Src.WORKED, listOf("How closely the band's heart rate matched the strap's"),
            "Not a test of the band's other numbers: only how close its live heart rate was to the strap's, second by second, while both were worn.",
            "Both send about one reading a second, so a quick change shows as a short gap between them; a loose band or a dry strap widens it.",
            keys = listOf("Band against strap")),
    )
}

/** I3's part on the outside hub: the strap's link (StrapAndroid.kt), its packets to the screens and a running test, band against strap. */
object StrapPart : OutPart {
    private var agree: AgreeCounter? = null

    override fun init(app: Context) {
        StrapLink.init(app)
    }

    override fun onBpm(now: Long, bpm: Int, rrMs: List<Int>) {
        agree?.band(now, bpm)
    }

    /** The app ticks (on screen, recording, a test, a hold): keep the strap linked; refresh band against strap. */
    override fun onSecond(now: Long, s: UiState) {
        StrapLink.tick(now)
        val a = agree ?: return
        val u = Out.state.strap
        if (u.compareFrom != 0L && now - u.compareFrom >= Strap.AGREE_MAX_S * 1000L) { stopCompare(now); return }
        val sum = a.sum()
        if (sum != u.agree) Out.set { it.copy(strap = it.strap.copy(agree = sum)) }
    }

    /** A packet from the strap (main thread). */
    fun onPacket(t: Long, r: HeartRate.Reading) {
        // C-26: a strap off the chest can send 0; no test or comparison sees a rate no heart makes
        if (HeartRate.plausible(r.bpm)) {
            agree?.strap(t, r.bpm)
            Lab.onStrap(t, r.bpm, r.rrMs)
        }
        Out.set { it.copy(strap = Strap.onPacket(it.strap, t, r.bpm, r.contact, r.rrMs)) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Strap) return
        val now = System.currentTimeMillis()
        when (val x = c.c) {
            StrapCmd.Cleared -> {
                agree = null
                StrapLink.cleared()
                Out.set { it.copy(strap = StrapUi(ready = true)) }
            }
            StrapCmd.Scan -> StrapLink.scan()
            StrapCmd.StopScan -> StrapLink.stopScan()
            is StrapCmd.PairWith -> { agree = null; StrapLink.pair(x.f) }
            StrapCmd.Forget -> {
                agree = null
                StrapLink.forget()
            }
            StrapCmd.CompareStart -> {
                agree = AgreeCounter()
                Out.set { it.copy(strap = it.strap.copy(compareFrom = now, agree = null)) }
            }
            StrapCmd.CompareStop -> stopCompare(now)
        }
    }

    private fun stopCompare(now: Long) {
        val sum = agree?.sum()
        agree = null
        Out.set { it.copy(strap = it.strap.copy(compareFrom = 0L, agree = sum)) }
        Strap.keepResult(now, sum)?.let { Lab.cmd(LabCmd.Keep(it)) }
    }
}
