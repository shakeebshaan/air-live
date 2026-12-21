package app.small.airlive

import java.math.BigDecimal
import kotlin.math.abs

/*
 * Air Live 4.13 fork B, V9 "Your own number": the formula. A small written-out parser and evaluator (no reflection, no
 * script engine): + - x / and brackets over named numbers and constants ("steps / sleep", "active minutes x 2 + circuits").
 * x, X, * and × all multiply; / and ÷ divide; a minus may stand before a number, a name or a bracket. Names are matched
 * whole and longest first ("sleep score" before "sleep"); constants may group thousands with commas ("1,000"). Pure logic
 * (JVM tests in FormulaTest.kt); the screens are ClearViews.kt's.
 */

/** A parsed formula. */
sealed interface Expr {
    data class Const(val v: Double) : Expr
    data class Ref(val key: String) : Expr
    data class Neg(val e: Expr) : Expr
    /** [op]: '+', '-', '*' or '/'. */
    data class Bin(val op: Char, val a: Expr, val b: Expr) : Expr
}

/** What the parser gives: a formula ([text] = its written form, [keys] = the numbers it reads), or where and why it does not read. */
sealed interface FParse {
    data class Ok(val expr: Expr, val text: String, val keys: Set<String>) : FParse

    /** [pos]: 0-based character the problem is at; [name]: the unknown name, when that is the problem; [atEnd]: the text ended too soon. */
    data class Err(val pos: Int, val msg: String, val name: String? = null, val atEnd: Boolean = false) : FParse {
        /** "Unknown name "stesp" at character 1" (positions counted from 1, as a person counts them). */
        val words: String get() = if (atEnd || pos < 0) msg else "$msg at character ${pos + 1}"
    }
}

/** One number a formula can name: [key] the number, [name] how it is written in a formula (lower case), [aliases] other ways to type it. */
class FName(val key: String, val name: String, val aliases: List<String> = emptyList())

object Formula {
    const val MAX_LEN = 160
    const val MAX_DEPTH = 12

    /** The numbers a formula can use: the 25 of [Metrics.all], 4.7's day-table extras, active minutes and circuits. */
    val NAMES: List<FName> = buildList {
        val more = mapOf(
            "steps" to listOf("step"),
            "kcal" to listOf("calories", "kcal"),
            "beats" to listOf("beats"),
            "rest" to listOf("resting", "rest", "resting hr"),
            "breath" to listOf("breathing rate", "breath"),
            "spo2" to listOf("blood oxygen"),
            "skin" to listOf("skin", "skin temp"),
            "vo2" to listOf("vo2"),
            "hrAvg" to listOf("hravg", "avg heart rate"),
            "wear" to listOf("wear", "worn"),
            "stress" to listOf("stress"),
            "sleep" to listOf("hours slept", "hours asleep", "sleep hours"),
            "deep" to listOf("deep"),
            "rem" to listOf("rem"),
            "sleepScore" to listOf("sleepscore"),
            "stressScore" to listOf("stressscore"),
            "debt" to listOf("debt"),
            "hrv7" to listOf("hrv7", "hrv seven nights"),
            "load" to listOf("load"),
            "fitAge" to listOf("fitage"),
        )
        for (d in Metrics.all) add(FName(d.key, d.name.lowercase().replace(",", "").replace(Regex(" +"), " "), more[d.key].orEmpty()))
        add(FName("bed", "bedtime", listOf("bed", "bed time")))
        add(FName("wake", "wake time", listOf("wake", "wake up")))
        add(FName("coffees", "coffees", listOf("coffee")))
        add(FName("drinks", "drinks", listOf("drink", "alcohol")))
        add(FName("lastBite", "last bite to bed", listOf("last bite", "lastbite")))
        add(FName("screen", "screen time", listOf("screen", "screen minutes")))
        add(FName("active", "active minutes", listOf("active")))
        add(FName("circuits", "circuits", listOf("circuit")))
    }

    /** Every way to write a name (lower case, single spaces) -> its key. */
    val LOOKUP: Map<String, String> = HashMap<String, String>().also { m ->
        for (n in NAMES) { m[n.name] = n.key; m[n.key.lowercase()] = n.key; for (a in n.aliases) m.putIfAbsent(a, n.key) }
    }

    private val CANON: Map<String, String> = NAMES.associate { it.key to it.name }

    /** How [key] is written in a formula ("resting heart rate"). */
    fun nameOf(key: String): String = CANON[key] ?: key

    // ------------------------------------------------------------ the words of a formula

    private class Tok(val kind: Char, val pos: Int, val num: Double = 0.0, val key: String = "")

    private class Fail(val err: FParse.Err) : Exception()

    private fun wordChar(c: Char) = c.isLetterOrDigit() || c == '\'' || c == '_'

    private fun signWord(k: Char) = when (k) { '*' -> "x"; else -> k.toString() }

    /** The text as numbers, names, signs and brackets; a name nobody knows or a sign a formula cannot use fails here. */
    private fun lex(t: String, lookup: Map<String, String>): List<Tok> {
        val out = ArrayList<Tok>()
        val n = t.length
        var i = 0
        while (i < n) {
            val c = t[i]
            when {
                c.isWhitespace() -> i++
                c == '+' -> { out += Tok('+', i); i++ }
                c == '-' || c == '−' || c == '–' -> { out += Tok('-', i); i++ }
                c == '*' || c == '×' -> { out += Tok('*', i); i++ }
                c == '/' || c == '÷' -> { out += Tok('/', i); i++ }
                c == '(' || c == ')' -> { out += Tok(c, i); i++ }
                c.isDigit() || (c == '.' && i + 1 < n && t[i + 1].isDigit()) -> {
                    var k = i
                    while (k < n && t[k].isDigit()) k++
                    // thousands grouped with commas: "1,000" (a comma followed by exactly three digits)
                    while (k < n && t[k] == ',' && (1..3).all { k + it < n && t[k + it].isDigit() } && (k + 4 >= n || !t[k + 4].isDigit())) k += 4
                    if (k < n && t[k] == '.' && k + 1 < n && t[k + 1].isDigit()) { k++; while (k < n && t[k].isDigit()) k++ }
                    val v = t.substring(i, k).replace(",", "").toDoubleOrNull() ?: throw Fail(FParse.Err(i, "This number does not read"))
                    out += Tok('n', i, num = v)
                    i = k
                }
                // a lone x multiplies ("steps x 2", "2x3"); inside a word it is a letter ("vo2 max")
                (c == 'x' || c == 'X') && (i == 0 || !t[i - 1].isLetter()) && (i + 1 >= n || !t[i + 1].isLetter()) -> { out += Tok('*', i); i++ }
                c.isLetter() -> {
                    // the words from here (runs of letters and digits split by spaces), up to a sign, a bracket or a lone x
                    val words = ArrayList<Pair<Int, Int>>()
                    var j = i
                    while (j < n && words.size < 6) {
                        var k = j
                        while (k < n && wordChar(t[k])) k++
                        if (k == j) break
                        val w = t.substring(j, k)
                        if (words.isNotEmpty() && (w == "x" || w == "X")) break
                        words += j to k
                        var s = k
                        while (s < n && t[s].isWhitespace()) s++
                        if (s >= n || !wordChar(t[s])) break
                        j = s
                    }
                    var hit = -1
                    var key = ""
                    for (w in words.size downTo 1) {
                        val phrase = (0 until w).joinToString(" ") { t.substring(words[it].first, words[it].second) }.lowercase()
                        val k = lookup[phrase]
                        if (k != null) { hit = w; key = k; break }
                    }
                    if (hit < 0) {
                        // the name as typed: its words up to the first that is a plain number
                        val shown = words.takeWhile { (a, b) -> a == words[0].first || t.substring(a, b).toDoubleOrNull() == null }
                            .joinToString(" ") { (a, b) -> t.substring(a, b) }
                        throw Fail(FParse.Err(i, "Unknown name \"$shown\"", shown))
                    }
                    out += Tok('k', i, key = key)
                    i = words[hit - 1].second
                }
                else -> throw Fail(FParse.Err(i, "\"$c\" is not a sign a formula can use (+ - x / and brackets)"))
            }
        }
        return out
    }

    // ------------------------------------------------------------ the parser: sums of products of signed values

    private class Parser(val toks: List<Tok>, val len: Int) {
        var i = 0
        var depth = 0

        fun all(): Expr {
            if (toks.isEmpty()) throw Fail(FParse.Err(-1, "Write a formula, for example steps / sleep"))
            val e = sum()
            val t = toks.getOrNull(i)
            if (t != null) throw Fail(if (t.kind == ')') FParse.Err(t.pos, "This bracket closes nothing") else FParse.Err(t.pos, "An operator (+ - x /) is missing"))
            return e
        }

        fun sum(): Expr {
            var a = product()
            while (true) {
                val t = toks.getOrNull(i) ?: break
                if (t.kind != '+' && t.kind != '-') break
                i++
                a = Expr.Bin(t.kind, a, product())
            }
            return a
        }

        fun product(): Expr {
            var a = signed()
            while (true) {
                val t = toks.getOrNull(i) ?: break
                if (t.kind != '*' && t.kind != '/') break
                i++
                a = Expr.Bin(t.kind, a, signed())
            }
            return a
        }

        fun signed(): Expr {
            val t = toks.getOrNull(i)
            if (t != null && t.kind == '-') {
                i++
                if (++depth > MAX_DEPTH * 2) throw Fail(FParse.Err(t.pos, "Too many minus signs in a row"))
                val e = Expr.Neg(signed())
                depth--
                return e
            }
            return value()
        }

        fun value(): Expr {
            val t = toks.getOrNull(i) ?: throw Fail(FParse.Err(len, "A number or a name is missing at the end", atEnd = true))
            return when (t.kind) {
                'n' -> { i++; Expr.Const(t.num) }
                'k' -> { i++; Expr.Ref(t.key) }
                '(' -> {
                    if (++depth > MAX_DEPTH) throw Fail(FParse.Err(t.pos, "Too many brackets inside each other"))
                    i++
                    val e = sum()
                    val c = toks.getOrNull(i)
                    when {
                        c == null -> throw Fail(FParse.Err(t.pos, "This bracket is never closed"))
                        c.kind == ')' -> { i++; depth-- }
                        c.kind == 'n' || c.kind == 'k' || c.kind == '(' -> throw Fail(FParse.Err(c.pos, "An operator (+ - x /) is missing"))
                        else -> throw Fail(FParse.Err(t.pos, "This bracket is never closed"))
                    }
                    e
                }
                ')' -> throw Fail(FParse.Err(t.pos, "A number or a name is missing before this bracket"))
                else -> throw Fail(FParse.Err(t.pos, "A number or a name is missing before \"${signWord(t.kind)}\""))
            }
        }
    }

    /**
     * Reads [text] into a formula: names from [lookup] (lower case phrase -> key), written back with [canon]. A formula
     * needs at least one name (constants alone are not a number of yours) and has [MAX_LEN] characters at most.
     */
    fun parse(text: String, lookup: Map<String, String> = LOOKUP, canon: (String) -> String = ::nameOf): FParse {
        if (text.length > MAX_LEN) return FParse.Err(MAX_LEN, "A formula has $MAX_LEN characters at most")
        return try {
            val e = Parser(lex(text, lookup), text.length).all()
            val keys = keys(e)
            if (keys.isEmpty()) FParse.Err(-1, "Use at least one of your numbers, not only constants")
            else FParse.Ok(e, render(e, canon), keys)
        } catch (f: Fail) {
            f.err
        }
    }

    /** The numbers a formula reads. */
    fun keys(e: Expr): Set<String> = when (e) {
        is Expr.Const -> emptySet()
        is Expr.Ref -> setOf(e.key)
        is Expr.Neg -> keys(e.e)
        is Expr.Bin -> keys(e.a) + keys(e.b)
    }

    /**
     * The formula's value from [v] (a number's value, null = none that day): null when any input is missing, on a division
     * by zero, or when the result is not a finite number.
     */
    fun eval(e: Expr, v: (String) -> Double?): Double? {
        val r = when (e) {
            is Expr.Const -> e.v
            is Expr.Ref -> v(e.key) ?: return null
            is Expr.Neg -> -(eval(e.e, v) ?: return null)
            is Expr.Bin -> {
                val a = eval(e.a, v)
                val b = eval(e.b, v)
                if (a == null || b == null) return null
                when (e.op) {
                    '+' -> a + b
                    '-' -> a - b
                    '*' -> a * b
                    else -> if (abs(b) < 1e-12) return null else a / b
                }
            }
        }
        return r.takeIf { it.isFinite() }
    }

    private fun prec(e: Expr): Int = when (e) {
        is Expr.Bin -> if (e.op == '+' || e.op == '-') 1 else 2
        is Expr.Neg -> 3
        else -> 4
    }

    /** A constant as written: "2", "0.5", "1000". */
    fun numWord(v: Double): String = try { BigDecimal.valueOf(v).stripTrailingZeros().toPlainString() } catch (_: Exception) { v.toString() }

    /** The formula written out with only the brackets it needs ("steps / (sleep x 60)"); x multiplies. */
    fun render(e: Expr, canon: (String) -> String = ::nameOf): String {
        fun r(x: Expr, need: Int): String {
            val s = when (x) {
                is Expr.Const -> numWord(x.v)
                is Expr.Ref -> canon(x.key)
                is Expr.Neg -> "-" + r(x.e, 3)
                is Expr.Bin -> {
                    val p = prec(x)
                    r(x.a, p) + " " + signWord(x.op) + " " + r(x.b, if (x.op == '-' || x.op == '/') p + 1 else p)
                }
            }
            return if (prec(x) < need) "($s)" else s
        }
        return r(e, 0)
    }
}
