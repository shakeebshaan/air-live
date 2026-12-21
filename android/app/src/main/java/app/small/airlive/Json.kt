package app.small.airlive

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/*
 * 4.1b: a small JSON tree, writer and reader. The AI insights build the request from it and read Groq's answer with it,
 * the same code on the phone and in the unit tests (Android's org.json is not in the JVM tests).
 */
sealed interface J {
    data class Obj(val m: LinkedHashMap<String, J> = LinkedHashMap()) : J {
        operator fun set(k: String, v: J) { m[k] = v }
        operator fun get(k: String): J? = m[k]
        fun str(k: String): String? = (m[k] as? Str)?.v
        fun num(k: String): Double? = (m[k] as? Num)?.v
        fun obj(k: String): Obj? = m[k] as? Obj
        fun arr(k: String): Arr? = m[k] as? Arr
    }
    data class Arr(val l: MutableList<J> = ArrayList()) : J {
        fun add(v: J) { l += v }
    }
    data class Str(val v: String) : J
    data class Num(val v: Double) : J
    data class Bool(val v: Boolean) : J
    data object Null : J
}

fun jObj(vararg kv: Pair<String, J>): J.Obj = J.Obj(LinkedHashMap<String, J>().apply { kv.forEach { put(it.first, it.second) } })
fun jArr(items: List<J>): J.Arr = J.Arr(items.toMutableList())
fun jStr(s: String): J.Str = J.Str(s)
fun jNum(d: Double): J.Num = J.Num(d)
fun jNum(i: Int): J.Num = J.Num(i.toDouble())

object Json {
    /** Compact ([indent] 0) or indented text; numbers print without a trailing ".0" and with at most 3 decimals. */
    fun write(v: J, indent: Int = 0): String = StringBuilder().also { w(v, it, indent, 0) }.toString()

    fun num(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return "null"
        if (abs(d - Math.rint(d)) < 1e-9 && abs(d) < 1e15) return String.format(Locale.US, "%d", Math.rint(d).toLong())
        return String.format(Locale.US, "%.3f", d).trimEnd('0').trimEnd('.')
    }

    private fun w(v: J, b: StringBuilder, ind: Int, depth: Int) {
        fun nl(d: Int) { if (ind > 0) { b.append('\n'); repeat(ind * d) { b.append(' ') } } }
        when (v) {
            is J.Obj -> {
                if (v.m.isEmpty()) { b.append("{}"); return }
                b.append('{')
                var first = true
                for ((k, x) in v.m) {
                    if (!first) b.append(',')
                    first = false
                    nl(depth + 1)
                    str(k, b); b.append(if (ind > 0) ": " else ":")
                    w(x, b, ind, depth + 1)
                }
                nl(depth); b.append('}')
            }
            is J.Arr -> {
                if (v.l.isEmpty()) { b.append("[]"); return }
                // short rows of plain values stay on one line
                val flat = ind > 0 && v.l.all { it !is J.Obj && it !is J.Arr } && v.l.size <= 12
                b.append('[')
                v.l.forEachIndexed { i, x ->
                    if (i > 0) b.append(if (flat) ", " else ",")
                    if (!flat) nl(depth + 1)
                    w(x, b, ind, depth + 1)
                }
                if (!flat) nl(depth)
                b.append(']')
            }
            is J.Str -> str(v.v, b)
            is J.Num -> b.append(num(v.v))
            is J.Bool -> b.append(v.v)
            J.Null -> b.append("null")
        }
    }

    private fun str(s: String, b: StringBuilder) {
        b.append('"')
        for (c in s) when (c) {
            '"' -> b.append("\\\"")
            '\\' -> b.append("\\\\")
            '\n' -> b.append("\\n")
            '\r' -> b.append("\\r")
            '\t' -> b.append("\\t")
            else -> if (c < ' ') b.append(String.format(Locale.US, "\\u%04x", c.code)) else b.append(c)
        }
        b.append('"')
    }

    class Bad(msg: String) : Exception(msg)

    /** Reads JSON text; throws [Bad] on anything that is not JSON. */
    fun parse(s: String): J {
        val p = P(s)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != s.length) throw Bad("text after the JSON")
        return v
    }

    private class P(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): J {
            if (i >= s.length) throw Bad("end of text")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> J.Str(string())
                't' -> lit("true", J.Bool(true))
                'f' -> lit("false", J.Bool(false))
                'n' -> lit("null", J.Null)
                else -> if (c == '-' || c.isDigit()) number() else throw Bad("unexpected '$c'")
            }
        }
        fun lit(w: String, v: J): J { if (!s.startsWith(w, i)) throw Bad("bad literal"); i += w.length; return v }
        fun obj(): J.Obj {
            val o = J.Obj(); i++; ws()
            if (i < s.length && s[i] == '}') { i++; return o }
            while (true) {
                ws(); if (i >= s.length || s[i] != '"') throw Bad("key expected")
                val k = string(); ws()
                if (i >= s.length || s[i] != ':') throw Bad("':' expected")
                i++; ws(); o.m[k] = value(); ws()
                if (i >= s.length) throw Bad("end of text in an object")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; return o }
                throw Bad("',' or '}' expected")
            }
        }
        fun arr(): J.Arr {
            val a = J.Arr(); i++; ws()
            if (i < s.length && s[i] == ']') { i++; return a }
            while (true) {
                ws(); a.l += value(); ws()
                if (i >= s.length) throw Bad("end of text in a list")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; return a }
                throw Bad("',' or ']' expected")
            }
        }
        fun string(): String {
            val b = StringBuilder(); i++
            while (true) {
                if (i >= s.length) throw Bad("end of text in a string")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (i >= s.length) throw Bad("bad escape")
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C'); 'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> { if (i + 4 > s.length) throw Bad("bad escape"); b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw Bad("bad escape '$e'")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }
        fun number(): J.Num {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return J.Num(s.substring(st, i).toDoubleOrNull() ?: throw Bad("bad number"))
        }
    }

    /** Rounds [v] to the nearest [step] (0.1, 1, 5, 100 ...), without float dust. */
    fun round(v: Double, step: Double): Double {
        val r = floor(v / step + 0.5) * step
        val dec = decimals(step)
        return if (dec == 0) Math.rint(r) else String.format(Locale.US, "%.${dec}f", r).toDouble()
    }

    fun decimals(step: Double): Int = when {
        step >= 1 -> 0
        step >= 0.1 -> 1
        step >= 0.01 -> 2
        else -> 3
    }
}
