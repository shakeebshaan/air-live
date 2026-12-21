package app.small.airlive

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Air Live 4.13 fork B: V8 saved chart views (two or three numbers laid over each other on one time axis, each on its own
 * scale, named and kept) and V9 your own number (a small formula over the numbers the app keeps, with its own history and
 * usual range, shared as a small text file). Pure logic here (JVM tests in ViewsTest.kt; the formula itself is Formula.kt),
 * the screens in ClearViews.kt, the Android reads in ViewsAndroid.kt. Only the definitions are kept (filesDir/views): every
 * value is worked out from the kept days when shown.
 */

// ---------------------------------------------------------------- what is kept

/** A saved chart view: two or three numbers ([keys]: the 25's keys, 4.7's day-table extras or "own:<id>") over the last [days] days. */
data class SavedView(val id: Int, val name: String, val keys: List<String>, val days: Int)

/** An own number: a [formula] (its written form) over the numbers the app keeps, its [unit] words and its better way ([up] null = neither). */
data class OwnNum(val id: Int, val name: String, val formula: String, val unit: String, val up: Boolean?) {
    val key: String get() = Views.OWN + id
}

/** A number a view or a formula can use. [group]: its index in [Views.GROUPS]. */
class VNum(val key: String, val name: String, val unit: String, val up: Boolean?, val group: Int)

object Views {
    /** Views and own numbers each: 20 at most. */
    const val MAX = 20
    const val OWN = "own:"
    val RANGES = listOf(30, 90, 365)
    val RANGE_WORDS = listOf("30 days", "90 days", "1 year")
    /** 4.7's day-table numbers that are not among the 25. */
    val EXTRAS = listOf("bed", "wake", "coffees", "drinks", "lastBite", "screen")
    val GROUPS = listOf("Your band's days", "Worked out by Air Live", "Your day", "Your own numbers", "In formulas only")
    /** Counts that add up through the day: today joins once it is complete (as 4.7's day table does). */
    val PARTIAL: Set<String> = ReadNums.all.filter { it.partial }.map { it.key }.toSet() + setOf("beats", "wear", "strain", "active", "circuits")
    /** A day needs this many minutes with a heart reading before its active minutes count (8 hours worn). */
    const val ACTIVE_WORN = 480

    fun rangeWord(days: Int): String = when (days) {
        30 -> "30 days"
        90 -> "90 days"
        365 -> "1 year"
        else -> "$days days"
    }

    private fun extraUnit(k: String) = when (k) {
        "bed", "wake" -> "clock time"
        "coffees" -> "coffees"
        "drinks" -> "drinks"
        "lastBite" -> "hours"
        "screen" -> "minutes"
        else -> ""
    }

    /** The 25 numbers, then 4.7's day-table extras. */
    val BASE: List<VNum> = Metrics.all.map { VNum(it.key, it.name, unitWord(it), it.up, if (it.ofDay != null) 0 else 1) } +
        EXTRAS.map { k -> ReadNums.byKey.getValue(k).let { VNum(k, it.name, extraUnit(k), it.up, 2) } }

    /** Worked out per day by this part for formulas only (not among the 25). */
    val FORMULA_ONLY: List<VNum> = listOf(VNum("active", "Active minutes", "minutes", true, 4), VNum("circuits", "Circuits", "circuits", true, 4))

    fun ownNum(o: OwnNum) = VNum(o.key, o.name, o.unit.ifBlank { "no unit" }, o.up, 3)

    /** What a view can lay over each other: the 25, the extras and your own numbers. */
    fun pickable(own: List<OwnNum>): List<VNum> = BASE + own.map(::ownNum)

    fun of(key: String, own: List<OwnNum>): VNum? =
        if (key.startsWith(OWN)) own.firstOrNull { it.key == key }?.let(::ownNum) else (BASE + FORMULA_ONLY).firstOrNull { it.key == key }

    /** Decimals for an own number's values: none when every value is whole or from 100 up, 1 from 10, else 2 (by the size of its middle value). */
    fun dec(values: Collection<Double>): Int {
        val m = Stats.median(values.map { abs(it) }) ?: return 1
        if (values.all { abs(it - Math.rint(it)) < 1e-9 }) return 0
        return when {
            m >= 100 -> 0
            m >= 10 -> 1
            else -> 2
        }
    }

    /** A value in its own words: "8,200 steps", "7 h 5 m", "23:30", "1,150 steps an hour". [dec]: an own number's decimals. */
    fun fmt(key: String, v: Double, own: List<OwnNum>, dec: Int = 1): String = when {
        key.startsWith(OWN) -> Fmt.num(v, dec) + (own.firstOrNull { it.key == key }?.unit?.takeIf { it.isNotBlank() }?.let { " $it" } ?: "")
        key == "active" -> Fmt.dur(v.roundToInt())
        key == "circuits" -> v.roundToInt().let { "$it circuit${if (it == 1) "" else "s"}" }
        key in EXTRAS -> ReadNums.fmt(key, v)
        else -> Metrics.byKey[key]?.let { numLine(it, v) } ?: Fmt.num(v, 1)
    }

    /** True when [o]'s formula reads active minutes (only then are they worked out from the band's minutes). */
    fun usesActive(o: OwnNum): Boolean = (Formula.parse(o.formula) as? FParse.Ok)?.keys?.contains("active") == true

    // ------------------------------------------------------------ circuits and active minutes per day

    /**
     * Circuits finished in Air Live per day: from the day of the first kept circuit to the day before [today] (today is not
     * over yet), 0 on a day with none. Before the first circuit there is no value.
     */
    fun circuits(starts: List<Long>, zone: ZoneId, today: LocalDate): Map<LocalDate, Double> {
        if (starts.isEmpty()) return emptyMap()
        val by = starts.groupingBy { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.eachCount()
        val out = TreeMap<LocalDate, Double>()
        var d = by.keys.min()
        while (d.isBefore(today)) { out[d] = (by[d] ?: 0).toDouble(); d = d.plusDays(1) }
        return out
    }

    /**
     * A day's active minutes from its heart rate by the minute (0 = no reading), the rule of Activity's Active minutes (F33):
     * a minute at 40-59 % of the heart rate reserve counts once, 60 % or more counts twice. Null when the band was worn
     * under [ACTIVE_WORN] minutes that day (a day mostly off the wrist is unknown, not zero).
     */
    fun activeMinutes(hr: IntArray, z: Zones): Int? {
        var worn = 0
        var m = 0
        for (v in hr) {
            if (v <= 0) continue
            worn++
            m += ActiveRule.points(v, z) // 6.0 C-59: the one rule
        }
        return if (worn < ACTIVE_WORN) null else m
    }

    // ------------------------------------------------------------ the lists

    fun nextId(ids: Collection<Int>): Int = (ids.maxOrNull() ?: 0) + 1

    /** [v] in place of the view with its id, else added at the end (at most [MAX]). Names and keys cleaned. */
    fun putView(list: List<SavedView>, v: SavedView): List<SavedView> {
        val c = v.copy(
            name = ViewsStore.clean(v.name, 40).ifEmpty { "View ${v.id}" }, keys = v.keys.distinct().take(3),
            days = v.days.takeIf { it in RANGES } ?: 90,
        )
        if (c.keys.isEmpty()) return list
        val i = list.indexOfFirst { it.id == v.id }
        return when {
            i >= 0 -> list.toMutableList().also { it[i] = c }
            list.size >= MAX -> list
            else -> list + c
        }
    }

    /** [o] in place of the own number with its id, else added (at most [MAX]); a formula that does not read is not kept. */
    fun putOwn(list: List<OwnNum>, o: OwnNum): List<OwnNum> {
        val p = Formula.parse(o.formula) as? FParse.Ok ?: return list
        val c = o.copy(name = ViewsStore.clean(o.name, 40).ifEmpty { p.text.replaceFirstChar { it.uppercase() }.take(40) }, formula = p.text, unit = ViewsStore.clean(o.unit, 24))
        val i = list.indexOfFirst { it.id == o.id }
        return when {
            i >= 0 -> list.toMutableList().also { it[i] = c }
            list.size >= MAX -> list
            else -> list + c
        }
    }

    /** One place up ([by] -1) or down (+1). */
    fun <T> move(list: List<T>, id: Int, by: Int, idOf: (T) -> Int): List<T> {
        val i = list.indexOfFirst { idOf(it) == id }
        val j = i + by
        if (i < 0 || j !in list.indices) return list
        return list.toMutableList().also { java.util.Collections.swap(it, i, j) }
    }

    /** A deleted own number leaves every view it was in. */
    fun dropKey(views: List<SavedView>, key: String): List<SavedView> = views.map { v -> if (key in v.keys) v.copy(keys = v.keys - key) else v }

    /** Keys a view can hold: the 25, the extras and the own numbers kept. */
    fun tidy(views: List<SavedView>, own: List<OwnNum>): List<SavedView> {
        val ok = BASE.map { it.key }.toSet() + own.map { it.key }
        return views.map { v -> v.copy(keys = v.keys.filter { it in ok }) }.filter { it.keys.isNotEmpty() }
    }

    // ------------------------------------------------------------ a view's lines, an own number's history

    /** A view's days: the last [days] days up to [today], oldest first. */
    fun dates(today: LocalDate, days: Int): List<LocalDate> = (days - 1 downTo 0).map { today.minusDays(it.toLong()) }

    /** One line of a view: its values on the view's days (null = no value), its own low and high and the days with a value. */
    class Line(val key: String, val values: List<Double?>) {
        val lo: Double? = values.filterNotNull().minOrNull()
        val hi: Double? = values.filterNotNull().maxOrNull()
        val n: Int = values.count { it != null }
    }

    fun line(book: Book, key: String, dates: List<LocalDate>): Line {
        val s = book.series(key)
        return Line(key, dates.map { s[it] })
    }

    /** Where [v] sits between a line's low (0) and high (1): each line on its own scale; a line that never moves sits in the middle. */
    fun frac(v: Double, lo: Double, hi: Double): Double = if (hi - lo < 1e-9) 0.5 else (v - lo) / (hi - lo)

    /** An own number as a day series (index 0 = its first day, up to [today]): its history chart and History.kt's usual range. */
    fun history(o: OwnNum, values: Map<LocalDate, Double>, today: LocalDate): SeriesData? {
        val first = values.keys.minOrNull() ?: return null
        val n = ChronoUnit.DAYS.between(first, today).toInt() + 1
        if (n <= 0) return null
        val v = DoubleArray(n) { Double.NaN }
        for ((d, x) in values) {
            val k = ChronoUnit.DAYS.between(first, d).toInt()
            if (k in 0 until n) v[k] = x
        }
        val def = SeriesDef(o.key, o.name, o.unit.trim(), Fam.BODY, o.up, "worked out each day: ${o.formula}", dec(values.values))
        return SeriesData(def, first, v)
    }
}

// ---------------------------------------------------------------- every number by day

/**
 * What the views and own numbers read: every kept day line, 4.7's day table (built only when an extra is asked for), the
 * back-dated scores, active minutes and circuits per day, the own numbers, and the day on show ([today]).
 */
class ViewIn(
    val days: List<DayRec>,
    val table: () -> DayTable,
    val scores: Map<LocalDate, Map<String, Double>>,
    val active: Map<LocalDate, Double>,
    val circuits: Map<LocalDate, Double>,
    val own: List<OwnNum>,
    val today: LocalDate,
)

/** Each number's values by day, worked out once and kept in memory while its inputs stay the same. */
class Book(private val i: ViewIn) {
    private val cache = HashMap<String, Map<LocalDate, Double>>()
    private val table by lazy { i.table() }
    val today: LocalDate get() = i.today
    val own: List<OwnNum> get() = i.own

    /**
     * [key]'s value on each day (a missing day = no value, never zero): the 25 from the day lines and the scores, the
     * extras from the day table, own numbers from their formula. Nothing after [today]; today only for numbers already
     * complete in the morning.
     */
    fun series(key: String): Map<LocalDate, Double> = cache[key] ?: build(key).also { cache[key] = it }

    private fun build(key: String): Map<LocalDate, Double> {
        val out = TreeMap<LocalDate, Double>()
        val t = i.today
        fun keep(d: LocalDate) = !d.isAfter(t) && !(d == t && key in Views.PARTIAL)
        when {
            key.startsWith(Views.OWN) -> i.own.firstOrNull { it.key == key }?.let { o -> (Formula.parse(o.formula) as? FParse.Ok)?.let { out.putAll(of(it)) } }
            key in Views.EXTRAS -> for ((d, m) in table.rows) m[key]?.let { if (keep(d)) out[d] = it }
            key == "active" -> for ((d, v) in i.active) if (keep(d)) out[d] = v
            key == "circuits" -> for ((d, v) in i.circuits) if (keep(d)) out[d] = v
            else -> {
                val def = Metrics.byKey[key] ?: return out
                val f = def.ofDay
                if (f != null) {
                    for (r in i.days) if (keep(r.date)) f(r)?.let { out[r.date] = it }
                } else {
                    for ((d, m) in i.scores) if (keep(d)) m[key]?.let { out[d] = it }
                }
            }
        }
        return out
    }

    /** A formula's value on every day all its numbers have one (a division by zero that day = no value). */
    fun of(p: FParse.Ok): Map<LocalDate, Double> {
        val ins = p.keys.map { series(it) }
        val out = TreeMap<LocalDate, Double>()
        if (ins.isEmpty()) return out
        for (d in ins.minBy { it.size }.keys) Formula.eval(p.expr) { k -> series(k)[d] }?.let { out[d] = it }
        return out
    }
}

// ---------------------------------------------------------------- the files

object ViewsStore {
    /** The first line of a shared own number file (".airnum"). */
    const val HEADER = "Air Live own number v1"
    /** A shared file larger than this is refused unread. */
    const val MAX_FILE = 4096

    /** A name or unit: no commas, semicolons or line breaks, at most [max] characters. */
    fun clean(s: String, max: Int): String = s.replace(Regex("[,;\\r\\n\\t]+"), " ").replace(Regex(" +"), " ").trim().take(max)

    /** views.csv: "id,days,key;key;key,name" a line, in the order shown. */
    fun viewsText(v: List<SavedView>): String = v.joinToString("") { "${it.id},${it.days},${it.keys.joinToString(";")},${clean(it.name, 40)}\n" }

    fun views(text: String): List<SavedView> = text.lineSequence().mapNotNull { l ->
        val p = l.split(',', limit = 4)
        if (p.size < 4) return@mapNotNull null
        val id = p[0].trim().toIntOrNull() ?: return@mapNotNull null
        val days = p[1].trim().toIntOrNull()?.takeIf { it in Views.RANGES } ?: 90
        val keys = p[2].split(';').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
        val name = clean(p[3], 40)
        if (keys.isEmpty() || name.isEmpty()) null else SavedView(id, name, keys, days)
    }.distinctBy { it.id }.take(Views.MAX).toList()

    private fun upWord(up: Boolean?) = when (up) {
        true -> "higher"
        false -> "lower"
        null -> "neither"
    }

    private fun upOf(w: String?): Boolean? = when (w?.trim()?.lowercase()) {
        "higher" -> true
        "lower" -> false
        else -> null
    }

    /** own.csv: "id,better,name,unit,formula" a line (the formula last: written out, it has no commas). */
    fun ownText(o: List<OwnNum>): String = o.joinToString("") { "${it.id},${upWord(it.up)},${clean(it.name, 40)},${clean(it.unit, 24)},${it.formula.replace(Regex("[\\r\\n]+"), " ")}\n" }

    fun own(text: String): List<OwnNum> = text.lineSequence().mapNotNull { l ->
        val p = l.split(',', limit = 5)
        if (p.size < 5) return@mapNotNull null
        val id = p[0].trim().toIntOrNull() ?: return@mapNotNull null
        val name = clean(p[2], 40)
        val f = p[4].trim()
        if (name.isEmpty() || f.isEmpty()) null else OwnNum(id, name, f, clean(p[3], 24), upOf(p[1]))
    }.distinctBy { it.id }.take(Views.MAX).toList()

    /** The shared file: the header, the name, the formula, the unit words and the better way. No values, no data. */
    fun fileText(o: OwnNum): String = "$HEADER\nname: ${clean(o.name, 40)}\nformula: ${o.formula}\nunit: ${clean(o.unit, 24)}\nbetter: ${upWord(o.up)}\n"

    /** "steps-an-hour-asleep.airnum". */
    fun fileName(o: OwnNum): String = o.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "own-number" } + ".airnum"

    sealed interface Read {
        /** [renamed]: a number with the same name was kept already, so " (2)" was added. */
        data class Ok(val o: OwnNum, val renamed: Boolean) : Read
        data class No(val why: String) : Read
    }

    /**
     * Opens a shared file against the own numbers kept ([own]); [id] for the new one. Refused with the reason: too large,
     * not an own number (the first line), made by a newer Air Live, no name or formula, a name this Air Live does not know
     * (the name said) or a formula that does not read, the same number kept already, or [Views.MAX] kept.
     */
    fun fromFile(text: String, own: List<OwnNum>, id: Int): Read {
        if (text.length > MAX_FILE) return Read.No("Not added: the file is larger than an own number can be.")
        val lines = text.lineSequence().map { it.removePrefix("\uFEFF").trim() }.filter { it.isNotEmpty() }.toList()
        val head = lines.firstOrNull()
        if (head != HEADER) {
            return Read.No(
                if (head != null && head.startsWith("Air Live own number v")) "Not added: the file was made by a newer Air Live (${head.removePrefix("Air Live own number ")})."
                else "Not added: this is not an Air Live own number (its first line is not \"$HEADER\").",
            )
        }
        fun field(k: String) = lines.drop(1).firstOrNull { it.lowercase().startsWith("$k:") }?.substringAfter(':')?.trim()
        val name = clean(field("name").orEmpty(), 40)
        val formula = field("formula").orEmpty()
        if (name.isEmpty()) return Read.No("Not added: the file has no name.")
        if (formula.isEmpty()) return Read.No("Not added: the file has no formula.")
        val p = Formula.parse(formula)
        if (p is FParse.Err) {
            return Read.No(
                if (p.name != null) "Not added: the formula uses \"${p.name}\", a name this Air Live does not know."
                else "Not added: the formula does not read (${p.words.replaceFirstChar { it.lowercase() }}).",
            )
        }
        val ok = p as FParse.Ok
        if (own.any { it.formula == ok.text && it.name.equals(name, ignoreCase = true) }) return Read.No("Already kept: $name.")
        if (own.size >= Views.MAX) return Read.No("Not added: you keep ${Views.MAX} own numbers, the most there can be. Delete one first.")
        var n = name
        var k = 2
        while (own.any { it.name.equals(n, ignoreCase = true) }) { n = clean(name.take(34) + " ($k)", 40); k++ }
        return Read.Ok(OwnNum(id, n, ok.text, clean(field("unit").orEmpty(), 24), upOf(field("better"))), n != name)
    }
}

// ---------------------------------------------------------------- the part

/** What this part draws (OutUi.views). */
data class ViewsUi(
    val ready: Boolean = false,
    val views: List<SavedView> = emptyList(),
    val own: List<OwnNum> = emptyList(),
    /** The back-dated scores by day (the history's), read off the main thread. */
    val scores: Map<LocalDate, Map<String, Double>> = emptyMap(),
    /** Active minutes by day from the band's minutes (worked out only while an own number uses them). */
    val active: Map<LocalDate, Double> = emptyMap(),
    /** Why there are no active minutes ("needs your age ..."), null = none missing. */
    val activeWhy: String? = null,
    /** The answer to the last Open a shared number (added, or refused and why). */
    val msg: String? = null,
)

sealed interface ViewsCmd {
    data class SaveView(val v: SavedView) : ViewsCmd
    data class DeleteView(val id: Int) : ViewsCmd
    data class MoveView(val id: Int, val by: Int) : ViewsCmd
    data class SaveOwn(val o: OwnNum) : ViewsCmd
    data class DeleteOwn(val id: Int) : ViewsCmd
    data class MoveOwn(val id: Int, val by: Int) : ViewsCmd
    /** Open a shared number: the document the system file picker gave; read and checked off the main thread, then added or refused. */
    data class OpenShared(val uri: String) : ViewsCmd
    /** The answer to Open a shared number was read: clear it. */
    data object Seen : ViewsCmd
    /** Delete all data (Settings > Band and data) removed this part's folder: drop the live state too. */
    data object Cleared : ViewsCmd
}

object ViewsText {
    /** One privacy paragraph. */
    const val PRIVACY = "Saved chart views and your own numbers (4.13): each view (its name, its two or three numbers and its range) and " +
        "each own number (its name, formula, unit words and better way) are kept on this phone in two small files in the app's " +
        "private storage (filesDir/views) until you delete them or use Delete all history. Their values are worked out from your kept days " +
        "each time they are shown and never stored; active minutes for a formula are worked out from the band's minutes and held " +
        "in memory only. Share makes a small text file with one own number's name, formula, unit words and better way (no values, " +
        "none of your data) and hands it only to the app you pick in Android's share sheet, on your tap. Open a shared number reads " +
        "only the one file you pick in Android's file picker. Nothing else leaves the phone."
    val CARDS: Map<String, Src> = mapOf("Saved chart views" to Src.SYNCED, "Your own numbers" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "Saved chart views" to "a list of your saved views; each view's numbers and their days are on its screen",
        "Your own numbers" to "a list of your formulas; each number's days and formula are on its screen",
    )
    val FEATURES: Map<String, String> = mapOf(
        "Saved chart views: two or three of your numbers" to "a view of several numbers on one time axis (each number has its own sheet)",
        "Own numbers: a formula you write" to "a tool to make numbers of your own from a formula (each has its own sheet)",
    )
    val NUMS: List<Num> = listOf(
        Num("ownNumber", Src.WORKED, listOf("An own number, worked out each day"),
            "Not a measurement and not one of Air Live's own methods: your formula over the numbers the app keeps, nothing more.",
            "It carries the weaknesses of every number in its formula, a day missing any of them has no value, and dividing by a small number makes it jump."),
    )
}

object ViewsPart : OutPart {
    private const val VIEWS = "views.csv"
    private const val OWN = "own.csv"
    private var dir: File? = null
    private var app: Context? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var busy = false
    @Volatile private var again = false
    @Volatile private var drop = false
    private var lastIns: Any? = null
    private var lastCheck = 0L
    private var lastSlow = 0L
    /** Active minutes per day already worked out (the worker thread only) and the zones they used. */
    private val actCache = HashMap<LocalDate, Int?>()
    private var actZones: Zones? = null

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
        this.app = app
        dir = File(app.filesDir, "views")
        val own = ViewsStore.own(read(OWN))
        val views = Views.tidy(ViewsStore.views(read(VIEWS)), own)
        Out.set { it.copy(views = it.views.copy(ready = true, views = views, own = own)) }
        refresh()
    }

    /** At most once a minute: the scores (and active minutes, when a formula uses them) again when the insights changed,
     *  and every 15 minutes (the back-dated scores land a little after the insights). */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastCheck < 60_000L) return
        lastCheck = now
        val slow = now - lastSlow >= 15 * 60_000L
        if (s.ins !== lastIns || slow) {
            lastIns = s.ins
            lastSlow = now
            refresh()
        }
    }

    /** Reads the back-dated scores and works out active minutes off the main thread (one low-priority thread). */
    private fun refresh() {
        if (app == null) return
        if (busy) { again = true; return }
        busy = true
        val t = Thread {
            try {
                do {
                    again = false
                    val scores = ViewsDroid.scores()
                    val act = if (Out.state.views.own.any { Views.usesActive(it) }) active() else null
                    Out.set { st ->
                        var v = st.views
                        if (scores != null) v = v.copy(scores = scores)
                        if (act != null) v = v.copy(active = act.first, activeWhy = act.second)
                        st.copy(views = v)
                    }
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

    /** Active minutes per kept minute day (worker thread): each day once per process, yesterday again each time. */
    private fun active(): Pair<Map<LocalDate, Double>, String?> {
        if (drop) { actCache.clear(); drop = false }
        val z = Out.ui().zones ?: return emptyMap<LocalDate, Double>() to "Active minutes need your age and resting heart rate for your zones (Settings > Your body and goals)."
        if (z != actZones) { actCache.clear(); actZones = z }
        val days = ViewsDroid.days() ?: return emptyMap<LocalDate, Double>() to null
        val first = days.minOfOrNull { it.date } ?: return emptyMap<LocalDate, Double>() to null
        val today = LocalDate.now()
        actCache.remove(today.minusDays(1))
        var d = first
        while (d.isBefore(today)) {
            if (!actCache.containsKey(d)) actCache[d] = ViewsDroid.minutes(d)?.let { Views.activeMinutes(it.hr, z) }
            d = d.plusDays(1)
        }
        val out = TreeMap<LocalDate, Double>()
        for ((k, v) in actCache) if (v != null) out[k] = v.toDouble()
        return out to null
    }

    private fun setViews(list: List<SavedView>) {
        Out.set { it.copy(views = it.views.copy(views = list)) }
        write(VIEWS, ViewsStore.viewsText(list))
    }

    private fun setOwn(list: List<OwnNum>) {
        Out.set { it.copy(views = it.views.copy(own = list)) }
        write(OWN, ViewsStore.ownText(list))
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Views) return
        val st = Out.state.views
        when (val v = c.c) {
            is ViewsCmd.SaveView -> setViews(Views.putView(st.views, v.v))
            is ViewsCmd.DeleteView -> setViews(st.views.filter { it.id != v.id })
            is ViewsCmd.MoveView -> setViews(Views.move(st.views, v.id, v.by) { it.id })
            is ViewsCmd.SaveOwn -> {
                setOwn(Views.putOwn(st.own, v.o))
                if (Views.usesActive(v.o)) refresh()
            }
            is ViewsCmd.DeleteOwn -> {
                setOwn(st.own.filter { it.id != v.id })
                setViews(Views.dropKey(st.views, Views.OWN + v.id))
            }
            is ViewsCmd.MoveOwn -> setOwn(Views.move(st.own, v.id, v.by) { it.id })
            is ViewsCmd.OpenShared -> openShared(v.uri)
            ViewsCmd.Seen -> Out.set { it.copy(views = it.views.copy(msg = null)) }
            ViewsCmd.Cleared -> {
                drop = true
                Out.set { it.copy(views = ViewsUi(ready = true)) }
                refresh()
            }
        }
    }

    /** Reads the picked file off the main thread, then adds the number or says why not (on the main thread). */
    private fun openShared(uri: String) {
        val a = app ?: return
        val t = Thread {
            val text = ViewsDroid.readSmall(a, uri, ViewsStore.MAX_FILE + 1)
            main.post {
                val st = Out.state.views
                val r = if (text == null) ViewsStore.Read.No("Not added: the file could not be read.")
                else ViewsStore.fromFile(text, st.own, Views.nextId(st.own.map { it.id }))
                when (r) {
                    is ViewsStore.Read.Ok -> {
                        setOwn(st.own + r.o)
                        val how = if (r.renamed) " (renamed: a number with that name is kept already)" else ""
                        Out.set { it.copy(views = it.views.copy(msg = "Added \"${r.o.name}\" from the shared file$how.")) }
                        if (Views.usesActive(r.o)) refresh()
                    }
                    is ViewsStore.Read.No -> Out.set { it.copy(views = it.views.copy(msg = r.why)) }
                }
            }
        }
        t.isDaemon = true
        t.start()
    }
}
