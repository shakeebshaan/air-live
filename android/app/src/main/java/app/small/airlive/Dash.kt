package app.small.airlive

import android.content.Context
import androidx.compose.runtime.Immutable
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.14b, fork E: X22 the everything dashboard and X23 dashboard replay (pure part, the part and its words; the
 * screens are in ClearDash.kt).
 *
 * X22: one tile for every feature that has a number. The tile list is not written by hand: it is built at run time from the
 * app's own registries, so a number added anywhere shows up without a change here:
 *  - every history series (Metrics.all: the 25 day numbers and scores) and every kept result of a test or game
 *    (LabMetrics.all, which holds the parts' kept numbers: games, checks, efforts, strength, training, angles, arcade ...):
 *    a tile each, its value read from the day lines, the back-dated scores or the kept results, its history line drawn;
 *  - every number of the trust layer's list (Explain.NUMS, which holds each part's own list): the same number as a series
 *    joins that series' tile; one with a value source ([NumSrc], below) gets its own tile; one with no single value (a
 *    chart, a list, a sentence) or no value source yet is named with its reason ([Dash.reg] keeps every entry's fate, and
 *    DashTest names any entry with neither a tile nor a reason).
 * Tiles are grouped by tab (Today, Heart, Activity, Sleep, Trends, Games), searchable, pinnable and reorderable (kept in
 * filesDir/dash). A tile animates only when its value changes (count-up, line draw, ring fill, zone colour sweep); Motion
 * full, calm or off, and the phone's Remove animations means off.
 *
 * X23: a kept day played from 00:00 to 24:00 in 20 seconds: tiles with minute data (steps, heart rate, day high, average,
 * time worn, zone minutes, active minutes) move by the minute; the rest stay at their day value, labelled "whole day".
 * Replay reads the kept minutes and changes nothing.
 */

// ---------------------------------------------------------------- what a tile is

/** The tab a tile is grouped under. */
enum class DashGroup(val word: String) {
    TODAY("Today"), HEART("Heart"), ACTIVITY("Activity"), SLEEP("Sleep"), TRENDS("Trends"), GAMES("Games"),
}

/** What moves when a tile's value changes, besides the number counting up: a history line draws, a ring fills, a zone colour
 *  sweeps across, or the word fades in. */
enum class TileLook { COUNT, LINE, RING, ZONE, WORD }

/** Motion on the dashboard: full, calm (short and quiet) or off (every change at once; also when the phone's Remove
 *  animations is on). */
enum class DashMotion(val word: String, val key: String) {
    FULL("Full", "full"), CALM("Calm", "calm"), OFF("Off", "off");

    /** Count-up, line draw, ring fill and zone sweep times (ms; 0 = at once). */
    val countMs: Int get() = when (this) { FULL -> 600; CALM -> Motion.COUNT; OFF -> 0 }
    val drawMs: Int get() = when (this) { FULL -> 700; CALM -> Motion.LONG; OFF -> 0 }
    val sweepMs: Int get() = when (this) { FULL -> 500; CALM -> 0; OFF -> 0 }
    val fadeMs: Int get() = when (this) { FULL -> Motion.LONG; CALM -> Motion.SHORT; OFF -> 0 }

    companion object {
        fun of(key: String?): DashMotion = entries.firstOrNull { it.key == key } ?: FULL
    }
}

/** How a tile's number is written; the same function writes every frame of a count-up, so the last frame is the value. */
enum class NumFmt { COUNT, DEC1, DEC2, DUR_MIN, DUR_H, SIGNED0, SIGNED1, TIMES2, PCT, PM_MIN, NONE }

/**
 * One tile. [id]: "s:<series key>" for a history series or kept result, "n:<number id>" for a number of the trust layer.
 * [open]: the screen a tap opens (`number:<key>` or the screen that shows it). [also]: more words search finds it by.
 */
@Immutable
data class DashTile(
    val id: String, val name: String, val group: DashGroup, val src: Src, val look: TileLook, val open: String,
    val series: String? = null, val num: String? = null, val also: String = "",
)

/**
 * A tile's value now. [text] is the value as the app writes it; [num] the number behind it (count-up, ring) written by
 * [fmt]; [ring] 0..1 for a ring; [zone] 0..5 for the zone colour; [spark] the last 30 days (oldest first, null = no value
 * that day, never filled); [day] the day the value belongs to (null = live or not tied to a day); [note] the words under it
 * ("Today", "Live", "No reading"); [empty] = no value (drawn as a dash with the reason in [note]).
 */
@Immutable
data class DashVal(
    val text: String, val unit: String = "", val num: Double? = null, val fmt: NumFmt = NumFmt.NONE,
    val ring: Float? = null, val zone: Int? = null, val spark: List<Double?>? = null,
    val day: LocalDate? = null, val note: String = "", val empty: Boolean = false,
) {
    companion object {
        fun of(v: Double, f: NumFmt, unit: String, note: String, day: LocalDate? = null, ring: Float? = null, zone: Int? = null, spark: List<Double?>? = null) =
            DashVal(Dash.fmt(f, v), unit, v, f, ring, zone, spark, day, note)

        fun word(text: String, note: String, day: LocalDate? = null, zone: Int? = null) = DashVal(text, note = note, day = day, zone = zone)

        fun none(why: String) = DashVal("–", note = why, empty = true)
    }
}

/** What became of one registry entry: its own tile, the same number as another tile, or no tile and why. */
sealed interface Cover {
    data class Tile(val tile: String) : Cover
    data class Same(val tile: String, val why: String) : Cover
    data class None(val why: String) : Cover
}

/**
 * The tile list and every registry entry's fate. Entries: "series:<key>" (Metrics.all, LabMetrics.all) and "num:<id>"
 * (Explain.NUMS). [uncovered] = entries with neither a tile nor a named reason (DashTest names them).
 */
class DashReg(
    val tiles: List<DashTile>, val cover: Map<String, Cover>, val uncovered: List<String>, val names: Map<String, String>,
    /** Each own-number tile's value source, by tile id. */
    val srcOf: Map<String, NumSrc> = emptyMap(),
) {
    val byId: Map<String, DashTile> = tiles.associateBy { it.id }
    /** The features with no tile of their own and no other tile showing their number: name and reason. */
    val without: List<Pair<String, String>> get() = cover.mapNotNull { (e, c) -> (c as? Cover.None)?.let { (names[e] ?: e) to it.why } } +
        uncovered.map { (names[it] ?: it) to "no value source yet" }
    fun group(g: DashGroup): List<DashTile> = tiles.filter { it.group == g }
}

/**
 * What a number's value source reads: the app's state now, the day on screen ([today]: the insights' day, a past day when
 * one is open), the real day for the words under a value ([real]), the clock.
 */
class DashCtx(val s: UiState, val today: LocalDate, val now: Long, val zone: ZoneId, val real: LocalDate = today) {
    val ins: Ins? get() = s.insight
    /** The band's heart rate now, only when live (connected and fresh) and not on a past day. */
    val live: Int? get() = s.bpm?.takeIf { s.connected && s.hrStaleS <= Dash.LIVE_STALE_S && !s.past }
    fun dayOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    fun word(d: LocalDate?): String = Dash.dayWord(d, real)
    /** U12's four answers, worked out once for the four tiles that show them. */
    val answers: List<Answer>? by lazy { try { fourAnswers(s, today) } catch (_: Exception) { null } }
}

/** A section of the board: [prefix] keeps a pinned copy's key apart from the same tile in its group. */
@Immutable
data class DashSec(val key: String, val title: String, val tiles: List<DashTile>, val prefix: String)

/** A section on the board: [shown] as tiles, [empty] folded into one line of names (Dash.fold). */
@Immutable
data class DashFold(val shown: List<DashTile>, val empty: List<DashTile>)

/** One number's value source: its tile's name, group, look and screen, and how its value is read now (null = no value). */
class NumSrc(val id: String, val name: String, val group: DashGroup, val look: TileLook, val open: String, val get: (DashCtx) -> DashVal?)

// ---------------------------------------------------------------- the registry, the values, the words

object Dash {
    /** Motion choice (OutUi prefs). */
    const val MOTION = "x22.motion"
    /** A live heart rate older than this (seconds) is not shown as now. */
    const val LIVE_STALE_S = 10
    /** Days in a tile's history line. */
    const val SPARK_DAYS = 30
    /** Pinned tiles on the Today card. */
    const val TODAY_PINS = 4

    /** The registry, built once per process from the app's registries (their lists are fixed at run time). */
    val reg: DashReg by lazy { build() }

    /** Every history series and kept result, each key once (Metrics first). */
    fun seriesDefs(): List<SeriesDef> = (Metrics.all + LabMetrics.all).distinctBy { it.key }

    fun build(
        defs: List<SeriesDef> = seriesDefs(),
        nums: List<Num> = Explain.NUMS,
        srcs: Map<String, NumSrc> = DashNums.all,
        alias: Map<String, Pair<String, String>> = DashNums.ALIAS,
        none: Map<String, String> = DashNums.NONE,
        more: Map<String, List<NumSrc>> = DashNums.MORE,
        shortNames: Map<String, String> = DashNums.NAMES,
    ): DashReg {
        val tiles = ArrayList<DashTile>()
        val cover = LinkedHashMap<String, Cover>()
        val names = LinkedHashMap<String, String>()
        val uncovered = ArrayList<String>()
        val games = gameKeys()
        for (d in defs) {
            val t = DashTile(
                "s:${d.key}", d.name, groupOf(d, games), Sources.series(d), lookOf(d), "number:${d.key}", series = d.key,
                also = listOf(d.unit, d.how).joinToString(" "),
            )
            tiles += t
            cover["series:${d.key}"] = Cover.Tile(t.id)
            names["series:${d.key}"] = d.name
        }
        // a number that is a series' own number (its history screen's sheet) joins that series' tile
        val bySeries = HashMap<String, String>()
        for (d in defs) {
            val n = nums.firstOrNull { n -> n.whats.any { it == d.name + ", " } || d.name in n.keys } ?: continue
            bySeries.putIfAbsent(n.id, "s:${d.key}")
        }
        val numTiles = LinkedHashMap<String, DashTile>()
        val srcOf = HashMap<String, NumSrc>()
        for (n in nums) {
            val e = "num:${n.id}"
            val src = srcs[n.id]
            names[e] = src?.name ?: shortNames[n.id] ?: n.keys.firstOrNull() ?: n.card ?: n.whats.firstOrNull()?.trim()?.trimEnd(',', '.') ?: n.id
            when {
                bySeries[n.id] != null -> cover[e] = Cover.Same(bySeries.getValue(n.id), "the same number as its history")
                src != null -> {
                    val t = DashTile("n:${n.id}", src.name, src.group, n.src, src.look, src.open, num = n.id, also = n.whats.joinToString(" "))
                    numTiles[t.id] = t
                    srcOf[t.id] = src
                    cover[e] = Cover.Tile(t.id)
                }
                alias[n.id] != null -> cover[e] = alias.getValue(n.id).let { (tile, why) -> Cover.Same(tile, why) }
                none[n.id] != null -> cover[e] = Cover.None(none.getValue(n.id))
                else -> uncovered += e
            }
            // a number with more than one value on its screen (a kind each, a record each): a tile for each of the others
            for (m in more[n.id].orEmpty()) {
                val t = DashTile("n:${m.id}", m.name, m.group, n.src, m.look, m.open, num = n.id, also = n.whats.joinToString(" "))
                numTiles[t.id] = t
                srcOf[t.id] = m
            }
        }
        tiles += numTiles.values
        // an alias must point at a tile that exists (else it is a feature without a tile)
        val ids = tiles.map { it.id }.toSet()
        for ((e, c) in cover.entries.toList()) if (c is Cover.Same && c.tile !in ids) { cover.remove(e); uncovered += e }
        return DashReg(tiles, cover, uncovered, names, srcOf)
    }

    /** The games' kept numbers (K1-K6 and the 4.14b session games) go under Games. */
    private fun gameKeys(): Set<String> = (GameMetrics.all + ArcadeMetrics.all).map { it.key }.toSet() +
        LabKinds.games.mapNotNull { it.key }

    private val TODAY_SERIES = setOf("readiness", "steps", "stressScore")
    private val HEART_SERIES = setOf("rest", "hrv", "breath", "spo2", "skin", "vo2", "hrAvg", "beats", "wear", "stress", "hrv7", "fitAge")
    private val ACTIVITY_SERIES = setOf("distance", "kcal", "weight", "load", "strain")
    private val SLEEP_SERIES = setOf("sleep", "deep", "rem", "debt", "sleepScore")

    fun groupOf(d: SeriesDef, games: Set<String>): DashGroup = when {
        d.key in games -> DashGroup.GAMES
        d.key in TODAY_SERIES -> DashGroup.TODAY
        d.key in HEART_SERIES -> DashGroup.HEART
        d.key in ACTIVITY_SERIES -> DashGroup.ACTIVITY
        d.key in SLEEP_SERIES -> DashGroup.SLEEP
        d.fam == Fam.SLEEP -> DashGroup.SLEEP
        d.fam == Fam.MOVE -> DashGroup.ACTIVITY
        d.fam == Fam.SCORE -> DashGroup.TRENDS
        else -> DashGroup.HEART
    }

    private val RING_SERIES = setOf("readiness", "sleepScore", "stressScore")

    private val OF_100 = Regex("0 to 100|100 = |out of 100")

    /** A kept result its own words call a score of 0 to 100 (no unit). */
    fun of100(d: SeriesDef): Boolean = d.lab && d.unit.isEmpty() && OF_100.containsMatchIn(d.how)

    /** Scores out of 100 fill a ring; every other series draws its history line. */
    fun lookOf(d: SeriesDef): TileLook = if (d.key in RING_SERIES || of100(d)) TileLook.RING else TileLook.LINE

    // ---- writing a number (the same as numText in NumberDetail.kt for every series)

    fun fmt(f: NumFmt, v: Double): String = when (f) {
        NumFmt.COUNT -> Fmt.count(v)
        NumFmt.DEC1 -> Fmt.num(v, 1)
        NumFmt.DEC2 -> Fmt.num(v, 2)
        NumFmt.DUR_MIN -> Fmt.dur(v.roundToInt())
        NumFmt.DUR_H -> Fmt.dur((v * 60).roundToInt())
        NumFmt.SIGNED0 -> Fmt.change(v, 0)
        NumFmt.SIGNED1 -> Fmt.change(v, 1)
        NumFmt.TIMES2 -> String.format(Locale.US, "%.2f×", v)
        NumFmt.PCT -> Fmt.pct(v)
        NumFmt.PM_MIN -> "±${v.roundToInt()} min"
        NumFmt.NONE -> ""
    }

    fun fmtOf(d: SeriesDef): NumFmt = when (d.key) {
        "sleep", "wear" -> NumFmt.DUR_H
        "deep", "rem", "debt" -> NumFmt.DUR_MIN
        "skin" -> NumFmt.SIGNED1
        "load" -> NumFmt.TIMES2
        "distance" -> NumFmt.DEC1
        else -> when (d.dec) { 0 -> NumFmt.COUNT; 1 -> NumFmt.DEC1; else -> NumFmt.DEC2 }
    }

    /** The unit beside a series' value (as numText; a kept result its words call a 0-to-100 score says "of 100"). */
    fun unitOf(d: SeriesDef): String = when (d.key) {
        "sleep", "wear", "deep", "rem", "debt", "load" -> ""
        "skin" -> "°C"
        "distance" -> "km"
        else -> if (of100(d)) "of 100" else d.unit
    }

    /** "Today", "Yesterday", "Mon 7 Dec" (+ the year when not this year); null = "". */
    fun dayWord(d: LocalDate?, today: LocalDate): String = when {
        d == null -> ""
        d == today -> "Today"
        d == today.minusDays(1) -> "Yesterday"
        else -> Fmt.date(d, today)
    }

    // ---- series values

    /** A score's value today from the insights (the back-dated history holds the days before). */
    fun scoreToday(key: String, ins: Ins?): Pair<LocalDate, Double>? {
        ins ?: return null
        return when (key) {
            "readiness" -> ins.readiness?.let { it.date to it.score.toDouble() }
            "sleepScore" -> ins.sleepScore?.let { it.date to it.score.toDouble() }
            "stressScore" -> ins.stressScore?.let { it.date to it.score.toDouble() }
            "debt" -> ins.debt?.let { ins.today to it.owed.toDouble() }
            "hrv7" -> ins.hrvStatus?.let { ins.today to it.avg7 }
            "load" -> ins.load?.ratio?.let { ins.today to it }
            "strain" -> ins.strain?.let { ins.today to it.today.toDouble() }
            "fitAge" -> ins.fitness?.fitAge?.let { ins.today to it.toDouble() }
            else -> null
        }
    }

    /** One series' tile value from its days (up to [today]): the newest value, its day (worded against [real]), the last 30 days. */
    fun seriesVal(d: SeriesDef, pts: Map<LocalDate, Double>, today: LocalDate, real: LocalDate = today): DashVal {
        val newest = pts.keys.filter { !it.isAfter(today) }.maxOrNull()
            ?: return DashVal.none(if (d.lab) "No result kept yet" else "Nothing kept yet")
        val v = pts.getValue(newest)
        val spark = (SPARK_DAYS - 1 downTo 0).map { k -> pts[today.minusDays(k.toLong())] }
        val ring = if (lookOf(d) == TileLook.RING) (v / 100.0).toFloat().coerceIn(0f, 1f) else null
        // 5.2 row 16 (C-48 c): sleep debt is a 14-night total, never "Last night"
        val word = when {
            d.key == "debt" && newest == real -> "14 nights"
            d.fam == Fam.SLEEP && !d.lab && newest == real -> "Last night"
            else -> dayWord(newest, real)
        }
        return DashVal.of(v, fmtOf(d), unitOf(d), word, newest, ring = ring, spark = spark.takeIf { l -> l.count { it != null } >= 2 })
    }

    /**
     * Every series tile's value: day numbers from the insights' day lines, scores from the insights today and the
     * back-dated history ([scores], DashPart), kept results from the lab. Worked out again only when one of them changes.
     */
    fun seriesVals(
        s: UiState, today: LocalDate, zone: ZoneId, scores: Map<String, Map<LocalDate, Double>>, defs: List<SeriesDef> = seriesDefs(),
        real: LocalDate = today,
    ): Map<String, DashVal> {
        val ins = s.insight
        val days = ins?.year.orEmpty()
        val lab = LabMetrics.byDay(s.lab.results, zone)
        val labBy = HashMap<String, HashMap<LocalDate, Double>>()
        for ((day, m) in lab) for ((k, v) in m) labBy.getOrPut(k) { HashMap() }[day] = v
        val out = HashMap<String, DashVal>()
        for (d in defs) {
            val pts: Map<LocalDate, Double> = when {
                d.lab -> labBy[d.key].orEmpty()
                d.ofDay != null -> HashMap<LocalDate, Double>().also { m -> for (r in days) d.ofDay.invoke(r)?.let { m[r.date] = it } }
                else -> scores[d.key].orEmpty() + listOfNotNull(scoreToday(d.key, ins))
            }
            out["s:${d.key}"] = seriesVal(d, pts, today, real)
        }
        return out
    }

    /**
     * Every own-number tile's value now (cheap: each reads a field or two of the state). On a past day only the numbers read
     * from that day's insights are shown; the rest hold today's value, so they say so instead of standing beside the past.
     */
    fun numVals(reg: DashReg, c: DashCtx, only: Set<String>? = null): Map<String, DashVal> {
        val out = HashMap<String, DashVal>()
        for (t in reg.tiles) {
            if (only != null && t.id !in only) continue
            val src = reg.srcOf[t.id] ?: continue
            out[t.id] = if (c.s.past && src.id !in DashNums.PAST_OK) DashVal.none(PAST_NOTE)
                else try { src.get(c) } catch (_: Exception) { null } ?: DashVal.none("Nothing yet")
        }
        return out
    }

    const val PAST_NOTE = "Shown for today only"


    // ---- search and order

    /** Tiles whose name, group, source or own words hold every word of [q] (any case); blank = all. */
    fun search(tiles: List<DashTile>, q: String): List<DashTile> {
        val words = q.trim().lowercase(Locale.UK).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return tiles
        return tiles.filter { t ->
            val hay = (t.name + " " + t.group.word + " " + t.src.word + " " + t.also).lowercase(Locale.UK)
            words.all { hay.contains(it) }
        }
    }

    /**
     * What the board shows: with words in [q], the tiles that match (in the kept order); with [filter] "pinned" the pins; with
     * a group's word that group; else the pins (keys "p:") then every group. Each section: its key, title and tiles.
     */
    fun sections(reg: DashReg, pins: List<String>, order: List<String>, q: String, filter: String?): List<DashSec> {
        val pinned = pins.mapNotNull { reg.byId[it] }
        val sorted = DashLayout.sort(reg.tiles, order)
        val groups = DashGroup.entries.map { g -> g to sorted.filter { it.group == g } }.filter { it.second.isNotEmpty() }
        val pool = when (filter) {
            null -> sorted
            PINNED -> pinned
            else -> sorted.filter { it.group.word == filter }
        }
        if (q.isNotBlank()) {
            val hits = search(pool, q)
            return listOf(DashSec(FOUND, "${hits.size} found", hits, ""))
        }
        return when (filter) {
            null -> (if (pinned.isEmpty()) emptyList() else listOf(DashSec("pinned", "Pinned", pinned, "p:"))) +
                groups.map { (g, l) -> DashSec(g.name, g.word, l, "") }
            else -> listOf(DashSec(filter, if (filter == PINNED) "Pinned" else filter, pool, ""))
        }
    }

    const val PINNED = "pinned"

    /**
     * 4.15.1 (user ask, 13 Dec "Everything mostly empty"): a section's tiles with a value stay tiles; the ones with no value yet (a
     * test or game not taken, too few days, today-only on a past day) fold into one line of names under the section. Pinned
     * tiles and a search's hits stay whole: the user picked them. A tile with no value worked out counts as empty.
     */
    fun fold(sec: DashSec, vals: Map<String, DashVal>): DashFold {
        if (sec.key == PINNED || sec.key == FOUND) return DashFold(sec.tiles, emptyList())
        val (empty, shown) = sec.tiles.partition { vals[it.id]?.empty != false }
        return DashFold(shown, empty)
    }

    const val FOUND = "found"

    /**
     * 4.15.1 (user ask, 13 Dec "Nothing useful here show trends data ... datafull"): with nothing pinned, the Today card shows
     * trends instead of a sentence: the first [TODAY_AUTO] of these series that have a value and a 30-day line, in this order;
     * too few with a line = the ones with a value fill up.
     */
    val TODAY_AUTO_KEYS = listOf(
        "steps", "rest", "sleep", "hrv", "readiness", "stressScore", "sleepScore", "deep", "beats", "distance", "kcal", "wear", "breath", "spo2",
    )
    const val TODAY_AUTO = 6

    fun todayAuto(vals: Map<String, DashVal>, reg: DashReg = this.reg): List<DashTile> {
        val cands = TODAY_AUTO_KEYS.mapNotNull { reg.byId["s:$it"] }.filter { vals[it.id]?.empty == false }
        val lined = cands.filter { vals[it.id]?.spark != null }
        return (lined + (cands - lined.toSet())).take(TODAY_AUTO)
    }

    /** The live day: the insights' today, else the clock's date. */
    fun today(s: UiState, clock: java.time.Clock): LocalDate = s.insight?.today ?: LocalDate.now(clock)
}

/**
 * 4.15.1: a failed insights work-out in one line for the dashboard: the error, its message and the first frames (class.method:
 * line; the release build keeps line numbers, so its mapping.txt traces the names back). No health data is in it.
 */
object InsErr {
    fun of(e: Throwable): String =
        e.javaClass.name + (e.message?.let { ": " + it.take(80) } ?: "") + " | " +
            e.stackTrace.take(5).joinToString(" < ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
}

/** Pins and order, kept in filesDir/dash/layout.txt ("pins=a|b", "order=x|y"). Pure: tested off the phone. */
object DashLayout {
    fun parse(text: String): Pair<List<String>, List<String>> {
        var pins = emptyList<String>()
        var order = emptyList<String>()
        for (l in text.lines()) {
            val v = l.substringAfter('=', "").split('|').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            when (l.substringBefore('=').trim()) { "pins" -> pins = v; "order" -> order = v }
        }
        return pins to order
    }

    fun text(pins: List<String>, order: List<String>): String = "pins=${pins.joinToString("|")}\norder=${order.joinToString("|")}\n"

    /** Pin (at the end) or unpin [id]. */
    fun pin(pins: List<String>, id: String, on: Boolean): List<String> = if (on) (pins - id) + id else pins - id

    /** [id] moved [by] places (−1 up, +1 down) in [list]; out of range = unchanged. */
    fun move(list: List<String>, id: String, by: Int): List<String> {
        val i = list.indexOf(id)
        val j = i + by
        if (i < 0 || j !in list.indices) return list
        val m = list.toMutableList()
        m[i] = m[j]; m[j] = id
        return m
    }

    /** [id] moved [by] among [peers] (a group as shown); the group's new order is written into [order]. */
    fun moveIn(order: List<String>, peers: List<String>, id: String, by: Int): List<String> {
        val moved = move(peers, id, by)
        if (moved == peers) return order
        return order.filter { it !in peers } + moved
    }

    /** [tiles] in the kept order: tiles named in [order] first in that order, the rest after in registry order. */
    fun sort(tiles: List<DashTile>, order: List<String>): List<DashTile> {
        if (order.isEmpty()) return tiles
        val at = HashMap<String, Int>()
        order.forEachIndexed { i, id -> at.putIfAbsent(id, i) }
        return tiles.withIndex().sortedWith(compareBy({ at[it.value.id] ?: (order.size + it.index) })).map { it.value }
    }
}

// ---------------------------------------------------------------- X23 replay

/**
 * A kept day for replay, minute by minute from midnight. Each array has [size] + 1 entries: entry m is the value over the
 * minutes [0, m) (entry 0 = nothing yet, entry [size] = the whole day). [hr] m = the reading of the minute before m (0 =
 * none). Zone and active minutes use the zones as set now ([zoned] false = no zones: age not set).
 */
class ReplayDay(
    val date: LocalDate, val size: Int, val hr: IntArray, val steps: IntArray, val worn: IntArray, val zoneMin: IntArray,
    val active: IntArray, val high: IntArray, val avg: IntArray, val zoned: Boolean,
)

/** One replay tile that moves by the minute. */
class ReplayTile(val id: String, val name: String, val unit: String, val fmt: NumFmt, val src: Src, val look: TileLook, val of: (ReplayDay) -> IntArray, val how: String)

object Replay {
    /** 00:00 to 24:00 in this many seconds. */
    const val SECONDS = 20
    /** Motion off: one step a hour. */
    const val HOUR = 60

    fun of(m: Minutes, z: Zones?): ReplayDay {
        val n = m.size
        val hr = IntArray(n + 1); val steps = IntArray(n + 1); val worn = IntArray(n + 1); val zm = IntArray(n + 1)
        val act = IntArray(n + 1); val high = IntArray(n + 1); val avg = IntArray(n + 1)
        var sum = 0L
        for (i in 0 until n) {
            val b = m.hr[i]
            hr[i + 1] = max(0, b)
            steps[i + 1] = steps[i] + max(0, m.steps.getOrElse(i) { 0 })
            val on = b > 0
            worn[i + 1] = worn[i] + if (on) 1 else 0
            zm[i + 1] = zm[i] + if (on && z != null && z.zoneOf(b) >= 1) 1 else 0
            act[i + 1] = act[i] + if (on && z != null) ActiveRule.points(b, z) else 0 // 6.0 C-59: the one rule
            high[i + 1] = max(high[i], max(0, b))
            if (on) sum += b
            avg[i + 1] = if (worn[i + 1] == 0) 0 else (sum.toDouble() / worn[i + 1]).roundToInt()
        }
        return ReplayDay(m.date, n, hr, steps, worn, zm, act, high, avg, z != null)
    }

    /** The minute shown [sec] seconds into a play (00:00 to 24:00 in [SECONDS] s); motion off = whole hours only. */
    fun minuteAt(sec: Float, size: Int, still: Boolean): Int {
        val m = (sec / SECONDS * size).toInt().coerceIn(0, size)
        return if (still) min(size, m / HOUR * HOUR) else m
    }

    /** The next whole hour after [m] (motion off steps). */
    fun nextHour(m: Int, size: Int): Int = min(size, (m / HOUR + 1) * HOUR)

    /** Minutes a second of play. */
    fun perSecond(size: Int): Float = size.toFloat() / SECONDS

    /** "14:32" for minute [m] of the day (24:00 at the end). */
    fun clock(m: Int): String = if (m >= 24 * 60) "24:00" else Fmt.clock(m)

    val TILES: List<ReplayTile> = listOf(
        ReplayTile("steps", "Steps so far", "steps", NumFmt.COUNT, Src.SYNCED, TileLook.COUNT, { it.steps }, "the band's steps of each minute added up from midnight"),
        ReplayTile("hr", "Heart rate", "bpm", NumFmt.COUNT, Src.SYNCED, TileLook.ZONE, { it.hr }, "the band's heart rate of the minute just ended; its zone colour as your zones are set now"),
        ReplayTile("high", "Day high so far", "bpm", NumFmt.COUNT, Src.SYNCED, TileLook.COUNT, { it.high }, "the highest minute so far"),
        ReplayTile("avg", "Average so far", "bpm", NumFmt.COUNT, Src.WORKED, TileLook.COUNT, { it.avg }, "the mean of the worn minutes so far"),
        ReplayTile("worn", "Time worn so far", "", NumFmt.DUR_MIN, Src.WORKED, TileLook.COUNT, { it.worn }, "minutes with a heart reading so far"),
        ReplayTile("zone", "Zone minutes so far", "", NumFmt.DUR_MIN, Src.WORKED, TileLook.COUNT, { it.zoneMin }, "minutes in zones 1 to 5 so far, by your zones as set now"),
        ReplayTile("active", "Active minutes so far", "", NumFmt.DUR_MIN, Src.WORKED, TileLook.COUNT, { it.active }, "minutes at 40-59 % of your heart rate reserve count once, at 60 % or more twice (as MOVE > Active minutes counts them)"),
    )

    /** The day numbers that have no minute data: they stay at the day's value, labelled "whole day". */
    val DAY_KEYS = listOf("distance", "kcal", "beats", "stress", "rest", "hrv", "breath", "spo2", "skin", "sleep", "deep", "rem", "readiness", "sleepScore", "stressScore", "strain")

    /** Their values for [date]: the day lines for day numbers, the back-dated history for scores. */
    fun dayVals(date: LocalDate, days: List<DayRec>, scores: Map<String, Map<LocalDate, Double>>): List<Pair<SeriesDef, DashVal>> {
        val rec = days.firstOrNull { it.date == date }
        return DAY_KEYS.mapNotNull { k ->
            val d = Metrics.byKey[k] ?: return@mapNotNull null
            val v = if (d.ofDay != null) rec?.let { d.ofDay.invoke(it) } else scores[k]?.get(date)
            d to (v?.let { DashVal.of(it, Dash.fmtOf(d), Dash.unitOf(d), "whole day", date) } ?: DashVal.none("Not kept for this day"))
        }
    }

    /** The kept days that can be replayed (a day line with worn minutes), newest first, at most [n]. */
    fun days(days: List<DayRec>, today: LocalDate, n: Int = 14): List<LocalDate> =
        days.filter { (it.wear ?: 0) > 0 && !it.date.isAfter(today) }.map { it.date }.distinct().sortedDescending().take(n)
}

// ---------------------------------------------------------------- M9: what the frame meter's maths can say

object DashBudget {
    /** The frame budget at a refresh rate (ms). */
    fun budgetMs(hz: Float): Float = 1000f / hz

    /** Tiles on screen at once: rows that fit (a partly shown row counts) times columns. */
    fun visible(screenDp: Float, headDp: Float, tileDp: Float, gapDp: Float, cols: Int): Int {
        val rows = kotlin.math.ceil(((screenDp - headDp).coerceAtLeast(0f) + gapDp) / (tileDp + gapDp)).toInt()
        return rows * cols
    }

    /** Columns of the adaptive grid: as many tiles of at least [minDp] as fit in [widthDp] with [gapDp] between. */
    fun cols(widthDp: Float, minDp: Float, gapDp: Float): Int = max(1, ((widthDp + gapDp) / (minDp + gapDp)).toInt())
}

// ---------------------------------------------------------------- the part

data class DashUi(
    val ready: Boolean = false,
    /** Pinned tiles in their order (the first [Dash.TODAY_PINS] on the Today card). */
    val pins: List<String> = emptyList(),
    /** Tiles moved by hand, in their order (the rest keep the registry order). */
    val order: List<String> = emptyList(),
    /** The back-dated scores of the last 40 days (score key -> day -> value), for the score tiles' lines. */
    val scores: Map<String, Map<LocalDate, Double>> = emptyMap(),
    /** X23: the day asked for, the day loaded (null = none yet), loading, or no minutes kept for it. */
    val replayAsk: LocalDate? = null,
    val replay: ReplayDay? = null,
    val replayBusy: Boolean = false,
    val replayNone: Boolean = false,
)

sealed interface DashCmd {
    /** Delete all data removed filesDir/dash: drop the live state. */
    data object Cleared : DashCmd
    data class Pin(val id: String, val on: Boolean) : DashCmd
    /** Move [id] [by] places among [peers] (the group as shown). */
    data class Move(val id: String, val by: Int, val peers: List<String>) : DashCmd
    /** Move a pinned tile [by] places among the pins. */
    data class MovePin(val id: String, val by: Int) : DashCmd
    /** X23: load [date]'s kept minutes for replay. */
    data class Replay(val date: LocalDate) : DashCmd
}

object DashText {
    const val PRIVACY = "The everything dashboard and its replay (4.14b) add no new readings: every tile shows a number Air Live " +
        "already keeps or works out on this phone, and replay reads the kept minutes of the day you pick without changing them. " +
        "One small file in the app's private storage (filesDir/dash, no backup) keeps which tiles you pinned and the order you " +
        "set, until you change them; the Motion choice is kept with the app's other settings. It goes with Delete all history. " +
        "Nothing of it leaves the phone."

    const val HOW = "Each tile reads the same value its own screen shows: the band's day numbers from the days kept on this " +
        "phone, scores from their history, test and game results from the results kept, and the rest from the part that works " +
        "them out. Under each value: the day it belongs to (Today, Yesterday or its date, never an older value shown as now) " +
        "and where it comes from. A number that is the same as another tile's shares that tile; a feature with no single " +
        "number is listed at the end with the reason."
    const val FROM = "Your band (live and through Health Connect), this phone's sensors and what you log, and what Air Live " +
        "works out on this phone. Nothing is sent anywhere."

    const val REPLAY_HOW = "Tiles that move: steps (the band's steps of each minute added up from midnight), heart rate (the " +
        "minute just ended), day high and average so far, time worn (minutes with a heart reading), zone minutes (zones 1 to 5) " +
        "and active minutes (40-59 % of your heart rate reserve counts once, 60 % or more twice), zones as set now. Minutes run " +
        "from midnight to midnight; the day's end setting is not used here. The other numbers have no minutes kept, so they " +
        "stay at the day's value and say \"whole day\". With Motion off the day moves an hour at a time."
    const val REPLAY_FROM = "The minutes your band's heart rate and steps were kept on this phone for that day, read again; " +
        "replay changes nothing and saves nothing."

    /** The Today card (its "what" sheet lines are the dashboard's own, ClearDash.kt). */
    val CARDS: Map<String, Src> = mapOf("Everything dashboard" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf("Everything dashboard" to "pinned numbers, each with its own sum on its own card or screen")
    val FEATURES: Map<String, String> = mapOf(
        "One tile for every number Air Live shows" to "a page of numbers (each number has its own sheet on its screen)",
        "A kept day played from 00:00 to 24:00" to "a replay of a kept day (each number has its own sheet on its screen)",
    )
    val NUMS: List<Num> = emptyList()
}

object DashPart : OutPart {
    private var dir: File? = null
    @Volatile private var busy = false
    @Volatile private var again = false
    private var lastIns: Any? = null
    private var lastDay: LocalDate? = null
    private var lastCheck = 0L
    private var lastRead = 0L
    private const val FILE = "layout.txt"
    /** Days of back-dated scores kept for the score tiles' lines. */
    private const val SCORE_DAYS = 40L

    private fun read(name: String): String = try { dir?.let { File(it, name) }?.takeIf { it.exists() }?.zText() ?: "" } catch (_: Exception) { "" }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    override fun init(app: Context) {
        dir = File(app.filesDir, "dash")
        val (pins, order) = DashLayout.parse(read(FILE))
        Out.set { it.copy(dash = it.dash.copy(ready = true, pins = pins, order = order)) }
        refresh()
    }

    /** At most once a minute: read the back-dated scores again when the insights or the date changed, or after 30 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastCheck < 60_000L) return
        lastCheck = now
        val today = LocalDate.now()
        if (s.ins !== lastIns || today != lastDay || now - lastRead >= 30 * 60_000L) {
            lastIns = s.ins
            lastDay = today
            lastRead = now
            refresh()
        }
    }

    /** The last 40 days of each score from the back-dated history, off the main thread. */
    private fun refresh() {
        if (busy) { again = true; return }
        busy = true
        val t = Thread {
            try {
                do {
                    again = false
                    val e = Engine.peek() ?: break
                    val all = try { e.hist.scoreMap() } catch (_: Exception) { emptyMap() }
                    val from = LocalDate.now().minusDays(SCORE_DAYS)
                    val out = HashMap<String, HashMap<LocalDate, Double>>()
                    for ((d, m) in all) if (!d.isBefore(from)) for ((k, v) in m) out.getOrPut(k) { HashMap() }[d] = v
                    Out.set { st -> st.copy(dash = st.dash.copy(ready = true, scores = out)) }
                } while (again)
            } catch (_: Exception) {
            } finally {
                busy = false
            }
        }
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    /** X23: one day's kept minutes into a replay, off the main thread (nothing is written). */
    private fun load(date: LocalDate) {
        Out.set { it.copy(dash = it.dash.copy(replayAsk = date, replayBusy = true, replayNone = false)) }
        val t = Thread {
            val r = try {
                val m = Engine.peek()?.minutesRange(date, date)?.get(date)
                m?.takeIf { !it.isEmpty() }?.let { Replay.of(it, Out.ui().zones) }
            } catch (_: Exception) { null }
            Out.set { st -> if (st.dash.replayAsk != date) st else st.copy(dash = st.dash.copy(replay = r, replayBusy = false, replayNone = r == null)) }
        }
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    private fun save(u: DashUi) = write(FILE, DashLayout.text(u.pins, u.order))

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Dash) return
        when (val d = c.c) {
            is DashCmd.Pin -> Out.set { st -> st.copy(dash = st.dash.copy(pins = DashLayout.pin(st.dash.pins, d.id, d.on)).also(::save)) }
            is DashCmd.Move -> Out.set { st -> st.copy(dash = st.dash.copy(order = DashLayout.moveIn(st.dash.order, d.peers, d.id, d.by)).also(::save)) }
            is DashCmd.MovePin -> Out.set { st -> st.copy(dash = st.dash.copy(pins = DashLayout.move(st.dash.pins, d.id, d.by)).also(::save)) }
            is DashCmd.Replay -> if (Out.state.dash.replay?.date != d.date || Out.state.dash.replayNone) load(d.date)
            DashCmd.Cleared -> {
                Out.set { it.copy(dash = DashUi(ready = true)) }
                refresh()
            }
        }
    }
}

// ---------------------------------------------------------------- the numbers' value sources

/**
 * Where each number of the trust layer's list (Explain.NUMS) gets its value for a tile: [all] (its own tile), [ALIAS] (the
 * same number as another tile: target tile id and why), [NONE] (no single value: why). A number in none of them has no
 * value source yet and is named by DashTest and on the dashboard's last section.
 */
object DashNums {
    private val G_TODAY = DashGroup.TODAY
    private val G_HEART = DashGroup.HEART
    private val G_ACT = DashGroup.ACTIVITY
    private val G_SLEEP = DashGroup.SLEEP
    private val G_TRENDS = DashGroup.TRENDS
    private val ZONE_NAMES = listOf("Below zones", "Warm-up", "Easy", "Aerobic", "Threshold", "Max")

    /** The numbers read from the insights of the day on screen (right on a past day too). */
    val PAST_OK = setOf(
        "walkEff", "workoutEffort", "recoverTime", "energy", "nightHeart", "rhythm", "helps", "records", "clock", "weekGrid", "big",
        "records.steps", "records.sleep", "records.rest", "records.hrv", "big.climb", "big.beats", "big.steps", "rhythm.wake", "clock.low",
    )

    private fun d(x: Number?): Double? = x?.toDouble()
    private fun live(c: DashCtx): DashVal = DashVal.none(if (c.s.past) "Live numbers hide on a past day" else "No reading · band not connected")

    // ---- Today and Heart

    private fun heartNow(c: DashCtx): DashVal {
        val b = c.live ?: return live(c)
        return DashVal.of(b.toDouble(), NumFmt.COUNT, "bpm", "Live", zone = c.s.zones?.zoneOf(b))
    }

    private fun reserve(c: DashCtx): DashVal {
        val b = c.live ?: return live(c)
        val z = c.s.zones ?: return DashVal.none(if (c.s.age == null) "Needs your age for the zones" else "Needs a resting heart rate for the zones")
        val p = z.hrr(b)
        return DashVal.of(p.toDouble(), NumFmt.PCT, "of reserve", "Live", ring = (p / 100f).coerceIn(0f, 1f))
    }

    private fun zoneNow(c: DashCtx): DashVal {
        val b = c.live ?: return live(c)
        val z = c.s.zones ?: return DashVal.none(if (c.s.age == null) "Needs your age for the zones" else "Needs a resting heart rate for the zones")
        val k = z.zoneOf(b).coerceIn(0, 5)
        return DashVal.word(if (k == 0) "Below zones" else "Zone $k", if (k == 0) "Live" else "${ZONE_NAMES[k]} · Live", zone = k)
    }

    private fun nowVsUsual(c: DashCtx): DashVal {
        val b = c.live ?: return live(c)
        val t = Instant.ofEpochMilli(c.now).atZone(c.zone)
        val u = c.ins?.usual?.getOrNull(t.dayOfWeek.value - 1)?.getOrNull(t.hour) ?: return DashVal.none("No usual for this hour yet")
        return DashVal.of(b - u, NumFmt.SIGNED0, "bpm", "against your usual ${Fmt.num(u)} bpm at this hour")
    }

    private fun recovery(c: DashCtx): DashVal? = c.s.recoveries.lastOrNull()?.let { r ->
        DashVal.of(r.drop60.toDouble(), NumFmt.COUNT, "bpm in 1 min", c.word(c.dayOf(r.at)), c.dayOf(r.at))
    }

    private fun walkEff(c: DashCtx): DashVal? = c.ins?.walk?.months?.lastOrNull()?.let { m ->
        DashVal.of(m.second, NumFmt.DEC2, "steps a beat", m.first.month.getDisplayName(java.time.format.TextStyle.FULL, Locale.UK))
    }

    /** Minutes of today in zones 1 to 5 from today's merged minutes (the zones as set now). */
    private fun zoneMinutes(c: DashCtx): DashVal {
        val h = c.s.heartToday?.takeIf { it.date == c.today } ?: return DashVal.none("No minutes today yet")
        val z = c.s.zones ?: return DashVal.none(if (c.s.age == null) "Needs your age for the zones" else "Needs a resting heart rate for the zones")
        var n = 0
        for (i in 0 until min(h.upTo, h.bpm.size)) if (h.bpm[i] > 0 && z.zoneOf(h.bpm[i]) >= 1) n++
        return DashVal.of(n.toDouble(), NumFmt.DUR_MIN, "", "Today · zones 1 to 5", c.today)
    }

    // ---- Activity

    private fun forecast(c: DashCtx): DashVal? = if (c.s.past) null else StepsNow.forecastOf(c.s, c.today, c.zone)?.let { f -> // round 6 C-129: the one forecast
        DashVal.of(f.projected.toDouble(), NumFmt.COUNT, "steps", if (f.fromH == 0) "by midnight at your usual pace" else "by ${Fmt.clock(f.fromH * 60)} at your usual pace", c.today,
            ring = if (f.goal > 0) (f.soFar.toFloat() / f.goal).coerceIn(0f, 1f) else null)
    }

    private fun still(c: DashCtx): DashVal? = c.s.burn.ins?.sitting?.let { DashVal.of(it.sitMin.toDouble(), NumFmt.DUR_MIN, "", "sat still today", c.today) }

    private fun circuitHeart(c: DashCtx): DashVal? = c.s.burn.ins?.same?.pts?.lastOrNull()?.let { (t, b) ->
        DashVal.of(b.toDouble(), NumFmt.COUNT, "bpm", "last circuit · " + c.word(c.dayOf(t)), c.dayOf(t))
    }

    private fun workoutEffort(c: DashCtx): DashVal? = c.ins?.workouts?.items?.lastOrNull { it.load != null }?.let { w ->
        val day = w.w.start.atZone(c.zone).toLocalDate()
        DashVal.of(w.load!!.toDouble(), NumFmt.COUNT, "load", "last workout · " + c.word(day), day)
    }

    private fun recoverTime(c: DashCtx): DashVal? = c.ins?.recover?.let { r ->
        DashVal.of(r.hours * 60, NumFmt.DUR_MIN, "", "until " + Fmt.clock(r.until.atZone(c.zone).toLocalTime()))
    }

    private fun perBeat(c: DashCtx): DashVal? = c.s.trackStats?.mPerBeat?.let { DashVal.of(it, NumFmt.DEC2, "m a beat", "the route on the map") }
    private fun hills(c: DashCtx): DashVal? = c.s.trackStats?.bpmPerGrade?.let { DashVal.of(it, NumFmt.DEC1, "bpm per 1 % grade", "the route on the map") }

    private fun energy(c: DashCtx): DashVal? = c.ins?.balance?.let { b ->
        val i = b.kcalIn ?: return@let null
        val o = b.kcalOut ?: return@let null
        DashVal.of(i - o, NumFmt.SIGNED0, "kcal a day", "eaten minus burned · ${b.days} days logged")
    }

    private fun neat(c: DashCtx): DashVal? = c.s.burn.ins?.neat?.today?.let { DashVal.of(it.minutes.toDouble(), NumFmt.DUR_MIN, "", "moving outside workouts · " + c.word(it.date), it.date) }
    private fun weightTrend(c: DashCtx): DashVal? = c.s.burn.ins?.weight?.perWeek?.let { DashVal.of(it, NumFmt.SIGNED1, "kg a week", "your weigh-ins, 28 days") }

    private fun beatsPerStep(c: DashCtx): DashVal {
        val b = c.live ?: return live(c)
        val spm = c.s.spm?.takeIf { it >= 20 } ?: return DashVal.none("Walk with the phone to see it")
        return DashVal.of(b.toDouble() / spm, NumFmt.DEC2, "beats a step", "Live")
    }

    private fun spikes(c: DashCtx): DashVal? = if (!c.s.out.plans.ready) null else
        DashVal.of(c.s.out.plans.spikes.count { c.dayOf(it.t) == c.today }.toDouble(), NumFmt.COUNT, "today", "quick rises the phone could not explain", c.today)

    private fun daysSince(c: DashCtx): DashVal? = c.s.out.plans.since.firstOrNull { it.kind == SinceKind.HARD }?.let { i ->
        i.days?.let { DashVal.of(it.toDouble(), NumFmt.COUNT, "days", "since a hard effort") } ?: DashVal.none("No hard effort in the ${i.looked} days looked at")
    }

    private fun floorRun(c: DashCtx): DashVal? {
        val f = c.s.out.plans.floor.takeIf { c.s.out.plans.ready && it.isNotEmpty() } ?: return null
        var n = 0
        for (day in f.asReversed()) {
            if (day.date == c.today && day.met == null) continue
            if (day.met == true) n++ else break
        }
        return DashVal.of(n.toDouble(), NumFmt.COUNT, "days in a row", "your floor met")
    }

    private fun tosses(c: DashCtx): DashVal? = c.s.out.sense.bed.nights.lastOrNull()?.let { n ->
        DashVal.of(n.tosses.toDouble(), NumFmt.COUNT, "tosses", c.word(c.dayOf(n.end)), c.dayOf(n.end))
    }

    private fun indoorSpeed(c: DashCtx): DashVal? {
        val p = c.s.out.sense.pace
        if (!p.indoor) return DashVal.none("Indoor pace is off")
        val cad = p.cadence ?: return DashVal.none("Walk to see it")
        val st = p.strideM ?: return DashVal.none("Set your stride first")
        return DashVal.of(cad * st * 60 / 1000, NumFmt.DEC1, "km/h", "steps times your stride · Live")
    }

    // ---- Sleep

    private fun nightLow(c: DashCtx): DashVal? = c.ins?.night?.let { DashVal.of(it.low.toDouble(), NumFmt.COUNT, "bpm", "lowest last night at " + Fmt.clock(it.lowAt.atZone(c.zone).toLocalTime())) }
    private fun rhythm(c: DashCtx): DashVal? = c.ins?.rhythm?.let { DashVal.of(it.bedSd.toDouble(), NumFmt.PM_MIN, "", "bedtime spread · ${it.nights.size} nights") }
    private fun helps(c: DashCtx): DashVal? = c.ins?.helps?.let { DashVal.of(it.links.size.toDouble(), NumFmt.COUNT, "links", "passed the chance check · ${it.nights} nights") }
    private fun phoneNight(c: DashCtx): DashVal? = c.s.phone.nights.lastOrNull()?.let { DashVal.of(it.hourBefore.toDouble(), NumFmt.DUR_MIN, "", "phone in the hour before bed · " + c.word(it.date), it.date) }
    private fun daylight(c: DashCtx): DashVal? = c.s.trail.sun.lastOrNull { it.outdoor > 0 }?.let { DashVal.of(it.outdoor.toDouble(), NumFmt.DUR_MIN, "", "outdoors in daylight · " + c.word(it.date), it.date) }

    private fun lightsOut(c: DashCtx): DashVal? = if (c.s.past) null else eveOpportunity(c.s, c.now, c.zone)?.let { o ->
        DashVal.word(Fmt.clock(Instant.ofEpochMilli(o.lightsOut).atZone(c.zone).toLocalTime()), "lights out tonight for your sleep need")
    }

    // ---- Trends

    private fun records(c: DashCtx): DashVal? = c.ins?.records?.let { DashVal.of(it.current.toDouble(), NumFmt.COUNT, "days", "current run · ${it.days} days kept") }
    private fun bodyClock(c: DashCtx): DashVal? = c.ins?.clock?.let { DashVal.word(Fmt.clock(((it.peak * 60).roundToInt() % 1440 + 1440) % 1440), "your heart's daily peak · ${it.days} days") }
    private fun weekGrid(c: DashCtx): DashVal? = Patterns.busiest(c.s.out.patterns)?.let { (m, t) -> // round 5 C-116: one busiest hour
        DashVal.word(java.time.DayOfWeek.of(t.first + 1).getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK) + " " + Fmt.clock(t.second * 60), "your busiest hour · ${m.days} days")
    }
    private fun big(c: DashCtx): DashVal? = c.ins?.big?.let { DashVal.of(it.monthKm, NumFmt.DEC1, "km", "this month") }

    // ---- 4.7 experiments, after effects
    private fun expResult(c: DashCtx): DashVal? = c.s.out.exp.running?.let { e -> c.s.out.exp.views[e.id]?.result?.diff?.let { DashVal.word(e.outcome.change(it), "the running experiment") } }
    private fun worstNight(c: DashCtx): DashVal? = c.ins?.let { WorstNight.of(it.year, c.s.out.exp.scores, c.today, c.zone, DayTags.now.keys) }?.takeIf { it.standsOut }?.diff?.let {
        DashVal.of(-it, NumFmt.DUR_MIN, "", "less sleep on your worst night of the week")
    }
    private fun afterEffects(c: DashCtx): DashVal? = c.s.out.after.sets?.count { it.enough }?.let { DashVal.of(it.toDouble(), NumFmt.COUNT, "of ${AfterEvent.entries.size} kinds", "with enough days") }
    private fun logCurves(c: DashCtx): DashVal? = c.s.out.after.curves?.count { it.enough }?.let { DashVal.of(it.toDouble(), NumFmt.COUNT, "curves", "log buttons with enough taps") }
    private fun decisions(c: DashCtx): DashVal = DashVal.of(Decisions.rated(c.s.out.after.decisions).size.toDouble(), NumFmt.COUNT, "rated", "decisions kept")
    private fun illBack(c: DashCtx): DashVal = DashVal.of(c.s.out.after.ills.size.toDouble(), NumFmt.COUNT, "dates", "sick dates marked")

    // ---- 4.8 scale, food, price
    private fun realBurn(c: DashCtx): DashVal? = c.s.out.scale.res?.burn?.let { b -> d(b.real)?.let { DashVal.of(it, NumFmt.COUNT, "kcal a day", "from your weigh-ins and food logs") } }
    private fun plateau(c: DashCtx): DashVal? = c.s.out.scale.res?.plateau?.now?.let { p -> d(p.perWeek)?.let { DashVal.of(it, NumFmt.SIGNED1, "kg a week", "the plateau check's window") } }
    private fun waist(c: DashCtx): DashVal? = (d(c.s.out.scale.res?.waist?.latest) ?: d(c.s.out.scale.waists.lastOrNull()?.second))?.let { DashVal.of(it, NumFmt.DEC1, "cm", "your newest tape") }
    private fun fatSplit(c: DashCtx): DashVal? = d(c.s.out.scale.res?.split?.takeIf { it.shown }?.smooth?.lastOrNull()?.second)?.let { DashVal.of(it, NumFmt.DEC1, "kg fat", "smoothed, from the scale") }
    private fun weekendLeak(c: DashCtx): DashVal? = d(c.s.out.scale.res?.leak?.undo)?.let { DashVal.of(it * 100, NumFmt.PCT, "of the weekday gap", "undone at weekends") }
    private fun protein(c: DashCtx): DashVal? = d(c.s.out.food.intake?.on(c.today)?.protein)?.let { DashVal.of(it, NumFmt.COUNT, "g protein", "Today", c.today) }
    private fun mealClock(c: DashCtx): DashVal? = d(c.s.out.food.clock?.first?.width)?.let { DashVal.of(it, NumFmt.DUR_MIN, "wide", "first bites, last 30 days") }
    private fun cravings(c: DashCtx): DashVal? = d(c.s.out.food.crave?.today)?.let { DashVal.of(it, NumFmt.COUNT, "today", "cravings logged", c.today) }
    private fun walkPrice(c: DashCtx): DashVal? = d(c.s.out.price.prices?.firstOrNull { it.kind == PriceKind.WALK10 }?.kcal)?.let { DashVal.of(it, NumFmt.COUNT, "kcal", "a 10-minute walk, your own") }
    private fun rainSteps(c: DashCtx): DashVal? = d(c.s.out.price.wx?.firstOrNull { it.kind == PriceWxKind.RAIN }?.diff)?.let { DashVal.of(it, NumFmt.SIGNED0, "steps", "on rainy days against dry") }
    private fun screenTime(c: DashCtx): DashVal? = c.s.out.price.screen.lastOrNull()?.let { x -> d(x.screen)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "screen time · " + c.word(x.date), x.date) } }
    private fun lookShare(c: DashCtx): DashVal? = c.s.out.price.look?.lastOrNull { it.share != null }?.let { x -> d(x.share)?.let { DashVal.of(it, NumFmt.PCT, "of steps", "taken looking at the screen · " + c.word(x.date), x.date) } }
    private fun stepGoal(c: DashCtx): DashVal = DashVal.of(dayGoal(c.s).steps.toDouble(), NumFmt.COUNT, "steps", "today's goal", c.today)

    // ---- 4.9 the night read closely, habits
    private fun night(c: DashCtx) = c.s.out.cycles.night(c.today)
    private fun cycCycles(c: DashCtx): DashVal? = night(c)?.let { n -> DashVal.of(n.rounds.count { it.full }.toDouble(), NumFmt.COUNT, "full cycles", c.word(n.date), n.date) }
    private fun cycWakes(c: DashCtx): DashVal? = night(c)?.let { n -> DashVal.of(n.wakes.size.toDouble(), NumFmt.COUNT, "wake-ups", c.word(n.date), n.date) }
    private fun cycWind(c: DashCtx): DashVal? = night(c)?.let { n -> d(n.windDown?.within)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "heart within 10 beats before sleep · " + c.word(n.date), n.date) } }
    private fun cycOxygen(c: DashCtx): DashVal? = night(c)?.let { n -> d(n.spo2?.takeIf { it.shown }?.low)?.let { DashVal.of(it, NumFmt.DEC1, "% lowest", c.word(n.date), n.date) } }
    private fun cycFast(c: DashCtx): DashVal? = night(c)?.let { n -> d(n.fast?.minutes)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "asleep with a fast heart · " + c.word(n.date), n.date) } }
    private fun cycWaking(c: DashCtx): DashVal? = night(c)?.let { n -> d(n.waking?.rise)?.let { DashVal.of(it, NumFmt.SIGNED0, "bpm", "rise after waking · " + c.word(n.date), n.date) } }
    private fun lateCost(c: DashCtx): DashVal? = c.s.out.habits.res?.steal?.takeIf { it.lateShows }?.let { st ->
        val o = d(st.other.deep) ?: return@let null
        val l = d(st.late.deep) ?: return@let null
        DashVal.of(o - l, NumFmt.DUR_MIN, "", "less deep sleep after a late night")
    }
    private fun realNeed(c: DashCtx): DashVal? = d(c.s.out.habits.res?.need?.median)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "your real sleep need a night") }
    private fun darkScreen(c: DashCtx): DashVal? = d(c.s.out.habits.res?.dark?.dark)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "phone use in a dark room") }

    // ---- 4.10 pulse, ways, gauges
    private fun pulseMid(c: DashCtx): DashVal? = c.s.out.pulse.days[c.today]?.let { Pulse.histo(it, null) }?.let { h -> d(h.dayMid)?.let { DashVal.of(it, NumFmt.COUNT, "bpm", "the day's middle minute", c.today) } }
    private fun pulseCalm(c: DashCtx): DashVal? = d(c.s.out.pulse.days[c.today]?.calm?.calm)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "calm minutes today", c.today) }
    private fun walkSpeed(c: DashCtx): DashVal? = d(c.s.out.ways.walk?.months?.lastOrNull { it.kmh != null }?.kmh)?.let { DashVal.of(it, NumFmt.DEC1, "km/h", "your usual walking speed") }
    private fun heatCost(c: DashCtx): DashVal? = d(c.s.out.ways.heat?.main?.cost5)?.let { DashVal.of(it, NumFmt.SIGNED0, "bpm", "per 5 °C warmer at your usual pace") }
    private fun pressure(c: DashCtx): DashVal? = PressureMath.latest(c.s.out.gauges.res?.pressure?.readings.orEmpty(), c.now)?.let { h ->
        DashVal.of(h.hpa.toDouble(), NumFmt.COUNT, "hPa", "air pressure · " + c.word(c.dayOf(h.t)), c.dayOf(h.t))
    }
    private fun heldLow(c: DashCtx): DashVal? = d(c.s.out.gauges.res?.tilt?.days?.firstOrNull { it.date == c.today }?.lowSec)?.let { DashVal.of(it / 60, NumFmt.DUR_MIN, "", "phone held low today", c.today) }
    private fun loud(c: DashCtx): DashVal? = d(c.s.out.gauges.res?.loud?.days?.firstOrNull { it.date == c.today }?.loud)?.let { DashVal.of(it, NumFmt.DUR_MIN, "", "loud in headphones today", c.today) }
    private fun climbs(c: DashCtx): DashVal = DashVal.of(ClimbMath.week(c.s.out.gauges.res?.climbs?.climbs.orEmpty(), c.today, c.zone).stairs.toDouble(), NumFmt.COUNT, "by stairs", "climbs in the last 7 days")

    // ---- 4.11 effort, records, strap
    private fun effortBest(c: DashCtx): DashVal? = d(c.s.out.effort.best?.thisMonth?.getOrNull(3)?.bpm)?.let { DashVal.of(it, NumFmt.COUNT, "bpm", "best 20 minutes this month") }
    private fun bpUsual(c: DashCtx): DashVal? = Recs.usual(c.s.out.records.bp, c.now)?.let { u ->
        DashVal.word("${Fmt.range(u.sysLo, u.sysHi)} / ${Fmt.range(u.diaLo, u.diaHi)}", "mmHg usual · ${u.n} readings")
    }
    private fun bpRoutine(c: DashCtx): DashVal? = c.s.out.records.routines.lastOrNull()?.let { st ->
        Recs.routine(st, c.s.out.records.bp, c.today, c.zone, c.ins?.year.orEmpty().associateBy { it.date }).result
    }?.let { r -> DashVal.word("${r.sys.roundToInt()}/${r.dia.roundToInt()}", "mmHg · the home routine's averages") }
    private fun strapHrv(c: DashCtx): DashVal? = Strap.hrvNow(c.s.out.strap.beats, c.now)?.let { h -> d(h.rmssd)?.let { DashVal.of(it, NumFmt.COUNT, "ms", "Strap live · last 60 s") } }

    // ---- 4.12 strength, training
    private fun pushPull(c: DashCtx): DashVal = PushPull.view(c.s.burn.runs, c.today, c.zone, DayTags.now.keys).week.ratio?.let {
        DashVal.of(it, NumFmt.DEC1, "to 1", "push to pull reps this week")
    } ?: DashVal.none("No pull reps this week")
    private fun circuitTime(c: DashCtx): DashVal? = c.s.burn.runs.maxByOrNull { it.start }?.let { r ->
        DashVal.word(CircuitTimes.dur(CircuitTimes.of(r).totalMs), "your last circuit · " + c.word(c.dayOf(r.start)), c.dayOf(r.start))
    }
    private fun easyShare(c: DashCtx): DashVal? = d(c.s.out.training.split?.weeks?.lastOrNull()?.takeIf { it.enough }?.easyPct)?.let { DashVal.of(it, NumFmt.PCT, "easy", "training minutes this week", ring = (it / 100).toFloat().coerceIn(0f, 1f)) }
    private fun monotony(c: DashCtx): DashVal? = d(c.s.out.training.same?.takeIf { it.shown && it.mean > 0.0 }?.monotony)?.let { DashVal.of(it, NumFmt.DEC1, "", "average ÷ spread of daily load") }
    private fun form(c: DashCtx): DashVal? = c.s.out.training.fresh?.takeIf { it.enough }?.past?.lastOrNull()?.let { p -> d(p.form)?.let { DashVal.of(it, NumFmt.SIGNED0, "", "form: fitness minus fatigue · " + c.word(p.date), p.date) } }

    // ---- 4.13 views, ranks, four questions
    private fun ownNumbers(c: DashCtx): DashVal = DashVal.of(c.s.out.views.own.size.toDouble(), NumFmt.COUNT, "own numbers", "worked out each day")
    private fun moved(c: DashCtx): DashVal? = d(c.s.out.ranks.moved?.moved)?.let { DashVal.of(it, NumFmt.COUNT, "numbers", "moved, last month against the month before") }
    private fun ask(c: DashCtx, id: String): DashVal? = c.answers?.firstOrNull { it.id == id }?.let { a ->
        if (!a.enough) DashVal.none(a.sentence) else DashVal.word(a.word, a.number.ifEmpty { "Today" })
    }

    // ---- 4.14 safe, charge
    private fun safeRead(c: DashCtx): DashVal? = d(c.s.out.safe.speed?.totalMs)?.let { DashVal.of(it, if (it < 10) NumFmt.DEC1 else NumFmt.COUNT, "ms", "to open the kept history") }
    private fun chargeDrain(c: DashCtx): DashVal? = d(c.s.out.charge.plan?.drain?.perHour)?.let { DashVal.of(it, NumFmt.DEC1, "% an hour", "the band's battery falls") }
    private fun chargeRate(c: DashCtx): DashVal? = d(c.s.out.charge.plan?.charge?.perHour)?.let { DashVal.of(it, NumFmt.COUNT, "% an hour", "the band's battery fills") }

    // ---- 4.14b forks A to D (games, catching up, the capture map)
    private fun catchToday(c: DashCtx): CatchUi? = c.s.out.catchUp.takeIf { it.ready && it.day == c.today && !c.s.past }
    private fun paceRace(c: DashCtx): DashVal? = catchToday(c)?.row(CatchKind.STEPS)?.let { r ->
        val at = r.at ?: return@let null
        r.diff?.let { DashVal.of(it, NumFmt.SIGNED0, "steps", "against your usual by " + Fmt.clock(at), c.today) }
    }
    private fun catchPlan(c: DashCtx): DashVal? = catchToday(c)?.plan(CatchKind.STEPS)?.walk?.let {
        DashVal.of(it.toDouble(), NumFmt.DUR_MIN, "", "of walking closes today's gap", c.today)
    }
    private fun weekCatch(c: DashCtx): DashVal? = catchToday(c)?.week(CatchKind.STEPS)?.diff?.let {
        DashVal.of(it, NumFmt.SIGNED0, "steps", "this week so far against your usual week", c.today)
    }
    private fun onPar(c: DashCtx): DashVal? = c.s.out.catchUp.takeIf { it.ready }?.streaks?.firstOrNull { it.kind == CatchKind.STEPS }?.let {
        DashVal.of(it.current.toDouble(), NumFmt.COUNT, "days in a row", "steps at or above your usual")
    }
    private fun usualActive(c: DashCtx): DashVal? = c.s.out.dayGames.boss?.takeIf { it.shown && it.date == c.today }?.usual?.let {
        DashVal.of(it.median, NumFmt.DUR_MIN, "", "your usual active minutes for this weekday", c.today)
    }
    private fun hexes(c: DashCtx): DashVal? = c.s.out.capture.takeIf { it.ready }?.let {
        DashVal.of(it.claims.size.toDouble(), NumFmt.COUNT, "hexes", "claimed on your recorded routes")
    }

    // ---- the other values of numbers with more than one (MORE)
    private fun dayNums(c: DashCtx): DayNums? {
        val h = c.s.heartToday?.takeIf { it.date == c.today && !c.s.past } ?: return null
        val upTo = min(h.upTo, h.bpm.size)
        // lowest, highest and coverage do not need the sleep lanes (only the waking and sleeping averages do)
        return DayNumbers.of(h.bpm, upTo, h.startMs, { false }, null)
    }
    private fun dayLow(c: DashCtx): DashVal? = dayNums(c)?.let { n -> n.low?.let { DashVal.of(it.toDouble(), NumFmt.COUNT, "bpm", "lowest minute today at " + Fmt.clock(Instant.ofEpochMilli(n.lowAt).atZone(c.zone).toLocalTime()), c.today) } }
    private fun dayHigh(c: DashCtx): DashVal? = dayNums(c)?.let { n -> n.high?.let { DashVal.of(it.toDouble(), NumFmt.COUNT, "bpm", "highest minute today at " + Fmt.clock(Instant.ofEpochMilli(n.highAt).atZone(c.zone).toLocalTime()), c.today) } }
    private fun dayCover(c: DashCtx): DashVal? = dayNums(c)?.takeIf { it.span > 0 }?.let { n ->
        DashVal.of(n.coverPct.toDouble(), NumFmt.PCT, "of today's minutes", "with a heart reading", c.today, ring = (n.coverPct / 100f).coerceIn(0f, 1f))
    }

    private fun recSteps(c: DashCtx): DashVal? = c.ins?.records?.steps?.let { (d, v) -> DashVal.of(v.toDouble(), NumFmt.COUNT, "steps", "best day · " + c.word(d), d) }
    private fun recSleep(c: DashCtx): DashVal? = c.ins?.records?.sleep?.let { (d, v) -> DashVal.of(v.toDouble(), NumFmt.DUR_MIN, "", "longest night · " + c.word(d), d) }
    private fun recRest(c: DashCtx): DashVal? = c.ins?.records?.rest?.let { (d, v) -> DashVal.of(v, NumFmt.COUNT, "bpm", "lowest day · " + c.word(d), d) }
    private fun recHrv(c: DashCtx): DashVal? = c.ins?.records?.hrv?.let { (d, v) -> DashVal.of(v, NumFmt.COUNT, "ms", "highest day · " + c.word(d), d) }

    private fun bigClimb(c: DashCtx): DashVal? = c.ins?.big?.let { DashVal.of(it.climbM, NumFmt.COUNT, "m", "climbed this month") }
    private fun bigBeats(c: DashCtx): DashVal? = c.ins?.big?.let { DashVal.of(it.weekBeats.toDouble(), NumFmt.COUNT, "beats", "this week") }
    private fun bigSteps(c: DashCtx): DashVal? = c.ins?.big?.let { DashVal.of(it.monthSteps.toDouble(), NumFmt.COUNT, "steps", "this month") }

    private fun wakeSpread(c: DashCtx): DashVal? = c.ins?.rhythm?.let { DashVal.of(it.wakeSd.toDouble(), NumFmt.PM_MIN, "", "wake-time spread · ${it.nights.size} nights") }
    private fun clockLow(c: DashCtx): DashVal? = c.ins?.clock?.let { DashVal.word(Fmt.clock(((it.low * 60).roundToInt() % 1440 + 1440) % 1440), "your heart's daily low · ${it.days} days") }
    private fun longestSit(c: DashCtx): DashVal? = c.s.burn.ins?.sitting?.longest?.let { DashVal.of(it.len.toDouble(), NumFmt.DUR_MIN, "", "longest sit today", c.today) }
    private fun sitsOverHour(c: DashCtx): DashVal? = c.s.burn.ins?.sitting?.let { DashVal.of(it.over60.toDouble(), NumFmt.COUNT, "sits", "of an hour or more today", c.today) }

    private fun price(k: PriceKind): (DashCtx) -> DashVal? = { c ->
        c.s.out.price.prices?.firstOrNull { it.kind == k }?.kcal?.let { DashVal.of(it, NumFmt.COUNT, "kcal", k.per + ", your own") }
    }
    private fun wx(k: PriceWxKind): (DashCtx) -> DashVal? = { c ->
        c.s.out.price.wx?.firstOrNull { it.kind == k }?.diff?.let { DashVal.of(it.toDouble(), NumFmt.SIGNED0, "steps", k.title.lowercase(Locale.UK) + " against fine days") }
    }
    private fun pace(k: CatchKind): (DashCtx) -> DashVal? = { c ->
        catchToday(c)?.row(k)?.let { r -> val at = r.at ?: return@let null; r.diff?.let { DashVal.of(it, NumFmt.SIGNED0, k.unit, "against your usual by " + Fmt.clock(at), c.today) } }
    }
    private fun plan(k: CatchKind): (DashCtx) -> DashVal? = { c ->
        catchToday(c)?.plan(k)?.walk?.let { DashVal.of(it.toDouble(), NumFmt.DUR_MIN, "", "of walking closes today's gap in ${k.lower}", c.today) }
    }
    private fun week(k: CatchKind): (DashCtx) -> DashVal? = { c ->
        catchToday(c)?.week(k)?.diff?.let { DashVal.of(it, NumFmt.SIGNED0, k.unit, "this week so far against your usual week", c.today) }
    }
    private fun streak(k: CatchKind): (DashCtx) -> DashVal? = { c ->
        c.s.out.catchUp.takeIf { it.ready }?.streaks?.firstOrNull { it.kind == k }?.let { DashVal.of(it.current.toDouble(), NumFmt.COUNT, "days in a row", "${k.lower} at or above your usual") }
    }

    /** The other values of a number (key: its Explain id), each its own tile; ids "<number id>.<part>". */
    val MORE: Map<String, List<NumSrc>> by lazy {
        val others = CatchKind.entries.filter { it != CatchKind.STEPS }
        mapOf(
            "dayHeartNums" to listOf(
                src("dayHeartNums.low", "Lowest heart rate today", G_HEART, TileLook.COUNT, "tab:1", ::dayLow),
                src("dayHeartNums.high", "Highest heart rate today", G_HEART, TileLook.COUNT, "tab:1", ::dayHigh),
                src("dayHeartNums.cover", "Heart coverage today", G_HEART, TileLook.RING, "tab:1", ::dayCover),
            ),
            "records" to listOf(
                src("records.steps", "Most steps in a day", G_TRENDS, TileLook.COUNT, "records", ::recSteps),
                src("records.sleep", "Longest night's sleep", G_TRENDS, TileLook.COUNT, "records", ::recSleep),
                src("records.rest", "Lowest resting heart rate", G_TRENDS, TileLook.COUNT, "records", ::recRest),
                src("records.hrv", "Highest HRV", G_TRENDS, TileLook.COUNT, "records", ::recHrv),
            ),
            "big" to listOf(
                src("big.climb", "Climb this month", G_TRENDS, TileLook.COUNT, "big", ::bigClimb),
                src("big.beats", "Heartbeats this week", G_TRENDS, TileLook.COUNT, "big", ::bigBeats),
                src("big.steps", "Steps this month", G_TRENDS, TileLook.COUNT, "big", ::bigSteps),
            ),
            "rhythm" to listOf(src("rhythm.wake", "Wake-time rhythm", G_SLEEP, TileLook.COUNT, "rhythm", ::wakeSpread)),
            "clock" to listOf(src("clock.low", "Body clock low", G_TRENDS, TileLook.WORD, "clock", ::clockLow)),
            "still" to listOf(
                src("still.longest", "Longest sit", G_ACT, TileLook.COUNT, "move", ::longestSit),
                src("still.hour", "Sits of an hour", G_ACT, TileLook.COUNT, "move", ::sitsOverHour),
            ),
            "priceList" to PriceKind.entries.filter { it != PriceKind.WALK10 }.map { k ->
                src("priceList.${k.key}", "Price of " + k.per, G_ACT, TileLook.COUNT, "calories", price(k))
            },
            "wxSteps" to PriceWxKind.entries.filter { it != PriceWxKind.RAIN && it != PriceWxKind.FINE }.map { k ->
                src("wxSteps.${k.key}", k.title + " and your steps", G_ACT, TileLook.COUNT, "steps", wx(k))
            },
            "paceRace" to others.map { k -> src("paceRace.${k.key}", k.title + " against your usual", G_TODAY, TileLook.COUNT, X414b.ROUTE + "catch", pace(k)) },
            "catchPlan" to others.map { k -> src("catchPlan.${k.key}", "Catch-up walk, " + k.lower, G_TODAY, TileLook.COUNT, X414b.ROUTE + "catch", plan(k)) },
            "weekCatch" to others.map { k -> src("weekCatch.${k.key}", "Week of " + k.lower + " against usual", G_TRENDS, TileLook.COUNT, X414b.ROUTE + "catch/week", week(k)) },
            "onPar" to others.map { k -> src("onPar.${k.key}", "On-par streak, " + k.lower, G_TRENDS, TileLook.COUNT, X414b.ROUTE + "catch/streaks", streak(k)) },
        )
    }

    private fun src(id: String, name: String, g: DashGroup, look: TileLook, open: String, get: (DashCtx) -> DashVal?) = NumSrc(id, name, g, look, open, get)

    /** Every number with its own tile, by its Explain id. */
    val all: Map<String, NumSrc> by lazy {
        listOf(
            // Today and Heart (Explain.kt)
            src("heartNow", "Heart now", G_HEART, TileLook.ZONE, "live", ::heartNow),
            src("reserve", "Heart rate reserve", G_HEART, TileLook.RING, "live", ::reserve),
            src("zones", "Heart zone now", G_HEART, TileLook.ZONE, "live", ::zoneNow),
            src("nowVsUsual", "Heart now against usual", G_HEART, TileLook.COUNT, "live", ::nowVsUsual),
            src("recovery", "Recovery, 1-minute drop", G_HEART, TileLook.COUNT, "recovery", ::recovery),
            src("walkEff", "Easy-walk efficiency", G_HEART, TileLook.COUNT, "fitness", ::walkEff),
            src("zoneMinutes", "Zone minutes", G_HEART, TileLook.COUNT, "tab:1", ::zoneMinutes),
            // Activity
            src("forecast", "Steps forecast", G_TODAY, TileLook.RING, "steps", ::forecast),
            src("still", "Sitting still", G_ACT, TileLook.COUNT, "move", ::still),
            src("circuitHeart", "Same circuit, heart", G_ACT, TileLook.COUNT, "circuit", ::circuitHeart),
            src("workoutEffort", "Last workout load", G_ACT, TileLook.COUNT, "workouts", ::workoutEffort),
            src("recoverTime", "Recovery time", G_ACT, TileLook.COUNT, "workouts", ::recoverTime),
            src("perBeat", "Distance per beat", G_ACT, TileLook.COUNT, "record", ::perBeat),
            src("hills", "Hill cost", G_ACT, TileLook.COUNT, "record", ::hills),
            src("energy", "Eaten against burned", G_ACT, TileLook.COUNT, "calories", ::energy),
            src("neat", "Everyday movement", G_ACT, TileLook.COUNT, "calories", ::neat),
            src("weight", "Weight trend", G_ACT, TileLook.COUNT, "weight", ::weightTrend),
            src("beatsPerStep", "Beats per step", G_ACT, TileLook.COUNT, "sensors", ::beatsPerStep),
            src("spikes", "Unexplained spikes", G_HEART, TileLook.COUNT, "context", ::spikes),
            src("daysSince", "Days since a hard effort", G_TODAY, TileLook.COUNT, "workouts", ::daysSince),
            src("floor", "Floor met", G_TODAY, TileLook.COUNT, "steps", ::floorRun),
            src("tosses", "Tosses in bed", G_SLEEP, TileLook.COUNT, "night", ::tosses),
            src("indoorSpeed", "Indoor speed", G_ACT, TileLook.COUNT, "sensors", ::indoorSpeed),
            // Sleep
            src("nightHeart", "Lowest night heart rate", G_SLEEP, TileLook.COUNT, "night", ::nightLow),
            src("rhythm", "Sleep rhythm", G_SLEEP, TileLook.COUNT, "rhythm", ::rhythm),
            src("helps", "What helps your sleep", G_SLEEP, TileLook.COUNT, "helps", ::helps),
            src("phoneNight", "Phone before bed", G_SLEEP, TileLook.COUNT, "sleepphone", ::phoneNight),
            src("daylight", "Daylight outdoors", G_SLEEP, TileLook.COUNT, "places", ::daylight),
            src("lightsOut", "Lights out tonight", G_TODAY, TileLook.WORD, "night", ::lightsOut),
            // Trends
            src("records", "Current streak", G_TRENDS, TileLook.COUNT, "records", ::records),
            src("clock", "Body clock peak", G_TRENDS, TileLook.WORD, "clock", ::bodyClock),
            src("weekGrid", "Busiest hour", G_TRENDS, TileLook.WORD, "weekgrid", ::weekGrid),
            src("big", "Distance this month", G_TRENDS, TileLook.COUNT, "big", ::big),
            // 4.7
            src("expResult", "Experiment so far", G_TRENDS, TileLook.WORD, X47.ROUTE + "exp", ::expResult),
            src("worstNight", "Worst night of the week", G_SLEEP, TileLook.COUNT, "rhythm", ::worstNight),
            src("afterEffects", "After effects", G_TRENDS, TileLook.COUNT, X47.ROUTE + "after", ::afterEffects),
            src("logCurve", "Log button curves", G_HEART, TileLook.COUNT, X47.ROUTE + "after/curves", ::logCurves),
            src("decisions", "Decisions rated", G_TRENDS, TileLook.COUNT, X47.ROUTE + "after/decisions", ::decisions),
            src("illBack", "Sick dates", G_TRENDS, TileLook.COUNT, X47.ROUTE + "after/ill", ::illBack),
            // 4.8
            src("realBurn", "Real burn", G_ACT, TileLook.COUNT, "calories", ::realBurn),
            src("plateau", "Plateau check", G_ACT, TileLook.COUNT, "weight", ::plateau),
            src("waistRatio", "Waist", G_ACT, TileLook.COUNT, "weight", ::waist),
            src("fatSplit", "Fat, from the scale", G_ACT, TileLook.COUNT, "weight", ::fatSplit),
            src("weekendLeak", "Weekend leak", G_ACT, TileLook.COUNT, "calories", ::weekendLeak),
            src("intake", "Protein today", G_ACT, TileLook.COUNT, "eating", ::protein),
            src("mealClock", "Meal clock", G_ACT, TileLook.COUNT, "eating", ::mealClock),
            src("cravings", "Cravings", G_ACT, TileLook.COUNT, X48.ROUTE + "food/cravings", ::cravings),
            src("priceList", "Price of a 10-minute walk", G_ACT, TileLook.COUNT, "calories", ::walkPrice),
            src("wxSteps", "Rain and your steps", G_ACT, TileLook.COUNT, "steps", ::rainSteps),
            src("screenSteps", "Screen time", G_ACT, TileLook.COUNT, X48.ROUTE + "price/screen", ::screenTime),
            src("lookSteps", "Steps looking at the screen", G_ACT, TileLook.COUNT, "steps", ::lookShare),
            src("goals", "Step goal", G_TODAY, TileLook.COUNT, X48.ROUTE + "price/goals", ::stepGoal),
            // 4.9
            src("cycCycles", "Sleep cycles", G_SLEEP, TileLook.COUNT, "night", ::cycCycles),
            src("cycWakeUps", "Wake-ups", G_SLEEP, TileLook.COUNT, "night", ::cycWakes),
            src("cycWindDown", "Wind-down before sleep", G_SLEEP, TileLook.COUNT, "night", ::cycWind),
            src("cycOxygen", "Night oxygen, lowest", G_SLEEP, TileLook.COUNT, "night", ::cycOxygen),
            src("cycFastHeart", "Fast heart asleep", G_SLEEP, TileLook.COUNT, "night", ::cycFast),
            src("cycWaking", "Heart after waking", G_SLEEP, TileLook.COUNT, "night", ::cycWaking),
            src("p5LateCost", "Cost of a late night", G_SLEEP, TileLook.COUNT, "rhythm", ::lateCost),
            src("p7RealNeed", "Real sleep need", G_SLEEP, TileLook.COUNT, "debt", ::realNeed),
            src("t11DarkScreen", "Screen in the dark", G_SLEEP, TileLook.COUNT, "sleepphone", ::darkScreen),
            // 4.10
            src("pulseHisto", "Middle minute of the day", G_HEART, TileLook.COUNT, "live", ::pulseMid),
            src("pulseCalm", "Calm minutes", G_HEART, TileLook.COUNT, "stress", ::pulseCalm),
            src("t5WalkSpeed", "Walking speed", G_HEART, TileLook.COUNT, "fitness", ::walkSpeed),
            src("s5HeatCost", "Heat cost", G_ACT, TileLook.COUNT, X410.ROUTE + "ways/heat", ::heatCost),
            src("t9Pressure", "Air pressure", G_HEART, TileLook.COUNT, X410.ROUTE + "gauges/pressure", ::pressure),
            src("t10HeldLow", "Phone held low", G_ACT, TileLook.COUNT, "sensors", ::heldLow),
            src("t12Loud", "Loud headphones", G_HEART, TileLook.COUNT, "context", ::loud),
            src("t14Climbs", "Stairs climbed", G_ACT, TileLook.COUNT, X410.ROUTE + "gauges/climbs", ::climbs),
            // 4.11
            src("effortBest", "Best 20 minutes", G_HEART, TileLook.COUNT, X411.ROUTE + "effort/best", ::effortBest),
            src("bpUsual", "Usual blood pressure", G_HEART, TileLook.WORD, X411.ROUTE + "records/bp", ::bpUsual),
            src("bpRoutine", "Home blood pressure routine", G_HEART, TileLook.WORD, X411.ROUTE + "records/bp", ::bpRoutine),
            src("strapHrv", "Strap HRV now", G_HEART, TileLook.COUNT, X411.ROUTE + "strap", ::strapHrv),
            // 4.12
            src("strengthBalance", "Push to pull", G_ACT, TileLook.COUNT, "circuit", ::pushPull),
            src("strengthTime", "Circuit time", G_ACT, TileLook.WORD, "circuit", ::circuitTime),
            src("s1EasyShare", "Easy share", G_ACT, TileLook.RING, "workouts", ::easyShare),
            src("s2Monotony", "Sameness", G_ACT, TileLook.COUNT, "workouts", ::monotony),
            src("s3Form", "Form", G_ACT, TileLook.COUNT, X412.ROUTE + "training/fresh", ::form),
            // 4.13
            src("ownNumber", "Own numbers", G_TRENDS, TileLook.COUNT, X413.ROUTE + "views/own", ::ownNumbers),
            src("movedMonth", "Moved this month", G_TRENDS, TileLook.COUNT, X413.ROUTE + "ranks/moved", ::moved),
            src("askHeart", "How is my heart?", G_TODAY, TileLook.WORD, "tab:0") { ask(it, "heart") },
            src("askFit", "Is my fitness rising?", G_TODAY, TileLook.WORD, "tab:0") { ask(it, "fit") },
            src("askOff", "Is anything off?", G_TODAY, TileLook.WORD, "tab:0") { ask(it, "off") },
            src("askHeading", "Where am I heading?", G_TODAY, TileLook.WORD, "tab:0") { ask(it, "heading") },
            // 4.14
            src("safeRead", "Opening the history", G_TRENDS, TileLook.COUNT, X414.ROUTE + "safe", ::safeRead),
            src("chargeDrain", "Band battery drain", G_TRENDS, TileLook.COUNT, X414.ROUTE + "charge", ::chargeDrain),
            src("chargeRate", "Band charging rate", G_TRENDS, TileLook.COUNT, X414.ROUTE + "charge", ::chargeRate),
            // 4.14b
            src("paceRace", "Steps against your usual", G_TODAY, TileLook.COUNT, X414b.ROUTE + "catch", ::paceRace),
            src("catchPlan", "Catch-up walk", G_TODAY, TileLook.COUNT, X414b.ROUTE + "catch", ::catchPlan),
            src("weekCatch", "Week against your usual", G_TRENDS, TileLook.COUNT, X414b.ROUTE + "catch/week", ::weekCatch),
            src("onPar", "On-par streak", G_TRENDS, TileLook.COUNT, X414b.ROUTE + "catch/streaks", ::onPar),
            src("x10usual", "Usual active minutes", DashGroup.GAMES, TileLook.COUNT, X414b.ROUTE + "games", ::usualActive),
            src("x8Hexes", "Hexes claimed", DashGroup.GAMES, TileLook.COUNT, X414b.ROUTE + "capture", ::hexes),
        ).associateBy { it.id }
    }

    /** The same number as another tile: target tile id and why. */
    val ALIAS: Map<String, Pair<String, String>> = mapOf(
        "dayHeart" to ("s:hrAvg" to "its day number is Average heart rate; the live one is Heart now"),
        "hrDist" to ("n:zoneMinutes" to "a spread of the day's minutes; its count is Zone minutes"),
        "dayHeartNums" to ("s:rest" to "its resting, average and total beats are tiles of their own, and today's lowest, highest and coverage; the waking and sleeping averages and the night dip need the sleep lanes, on its screen"),
        "night" to ("s:sleep" to "the same number as Sleep"),
        "smooth" to ("s:lab.repeat" to "the same test's kept number"),
        "stepsBoth" to ("s:steps" to "the band's side is Steps; the phone's own count is on its screen"),
        "ymca" to ("s:lab.stepTest" to "the same test's kept number"),
        "winddown" to ("s:${WindDown.KEY}" to "the same test's kept number"),
        "pulseBlocks" to ("s:beats" to "its total is Heartbeats; the split by what you did is on its screen"),
        "morningCheck" to ("s:lab.morning" to "the same check's kept number"),
        "downshift" to ("s:lab.downshift" to "the same check's kept number"),
        "breathOut" to ("s:lab.breathOut" to "the same check's kept number"),
        "chestBreath" to ("s:lab.chestBreath" to "the same check's kept number"),
        "effortThreshold" to ("s:lab.threshold" to "the same test's kept number"),
        "effortPast" to ("s:lab.thresholdPast" to "the same number's kept history"),
        "effortStand" to ("s:lab.standDay" to "the same number's kept history"),
        "bestPace" to ("s:lab.bestPace" to "the same test's kept number"),
        "strapAgree" to ("s:lab.strapAgree" to "the same check's kept number"),
        "strengthBench" to ("s:lab.benchPushups" to "each benchmark has its own tile"),
        "q4RpeGap" to ("s:lab.rpeGap" to "the same number's kept history"),
        "s9Sweat" to ("s:lab.sweat" to "the same number's kept history"),
        "romAngle" to ("s:lab.rom.forward" to "each angle has its own tile"),
        "stairPower" to ("s:lab.stairPower" to "the same test's kept number"),
        "walkRunWeek" to ("s:lab.walkrun" to "the same plan's kept number"),
    )

    /** Names for the list of numbers without a tile where the number's own words are cut short. */
    val NAMES: Map<String, String> = mapOf(
        "rises" to "Heart rises, tagged",
        "outdoorSleep" to "Days outdoors and your sleep",
        "liveKcal" to "Calories so far today",
    )

    /** Numbers with no single value for a tile, and why. */
    val NONE: Map<String, String> = mapOf(
        "context" to "one heart rate per meeting or app, listed on its screen",
        "rises" to "marks on the day's heart chart",
        "outdoorSleep" to "a link between two things, with its days on its screen",
        "goingOut" to "a time window from the weather forecast",
        "alarmWake" to "one line for each night",
        "fact" to "a sentence a day",
        "year" to "a list of facts about your year",
        "cloud" to "Google's own figures, shown only on its screen when the account is linked",
        "poincare" to "a picture of dots, each a pair of seconds",
        "liveKcal" to "worked out on its own screen while that screen is open",
        "floors" to "counted only while its screen is open",
        "session" to "one result for each thing you tagged",
        "closeGap" to "an evening line on its card from 18:00",
        "guideline" to "four ticks a week, counted on its screen",
        "strengthFade" to "one fade for each set of a circuit",
        "strengthHour" to "rows of 2-hour slots",
        "pacing" to "the evenness of the route on the map, worked out with its pauses",
        "rankDay" to "one rank on each number's own screen",
        "nextMiles" to "a list of marks",
        "x1carbs" to "an estimate range, low to high, on its screen",
        "x2fat" to "an estimate range, low to high, on its screen",
    )
}
