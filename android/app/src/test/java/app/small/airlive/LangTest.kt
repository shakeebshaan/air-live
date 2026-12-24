package app.small.airlive

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 4.13 V11 Hindi, Telugu or Urdu: the lookup, the tables' integrity and the coverage, measured from the sources (the same
 * walk as ExplainTest: each call's top-level arguments; here the word slots of the kit's components).
 */
class LangTest {

    // ---------------------------------------------------------------- the lookup

    @Test fun englishHasNoTable() {
        assertNull(Lang.words(AppLang.EN))
        assertEquals(AppLang.EN, AppLang.of(null))
        assertEquals(AppLang.EN, AppLang.of("xx"))
        assertEquals(AppLang.UR, AppLang.of("ur"))
        assertNull(Lang.coverageOwn(AppLang.EN))
    }

    @Test fun aHitGivesTheLanguageAMissStaysEnglish() {
        for (l in listOf(AppLang.HI, AppLang.TE, AppLang.UR)) {
            val w = Lang.words(l)!!
            assertTrue("$l has the tab names", TABS.all { w.has(it) })
            assertTrue(script(l).containsMatchIn(w["Today"]))
            assertTrue(script(l).containsMatchIn(w["Settings"]))
            // a miss: the English back, as it is
            assertEquals("6,214 steps so far", w["6,214 steps so far"])
            assertEquals("", w[""])
            // built once per language
            assertTrue(w === Lang.words(l))
        }
    }

    @Test fun theChipsNameEachLanguageInItsOwnScriptThenInEnglish() {
        assertEquals("English", AppLang.EN.chip)
        assertEquals("हिन्दी · Hindi", AppLang.HI.chip)
        assertEquals("తెలుగు · Telugu", AppLang.TE.chip)
        assertEquals("\u200Eاردو · Urdu", AppLang.UR.chip)
        assertTrue(AppLang.UR.rtl && !AppLang.HI.rtl)
    }

    @Test fun theCoverageLineIsHonest() {
        val hi = Lang.coverage(AppLang.HI)
        assertTrue(hi, hi.startsWith("Words on screens, cards, buttons and Settings in Hindi: "))
        assertTrue(hi.contains(" of ${Fmt.count(Lang.SCANNED)}; sentences built around your numbers stay English."))
        for (l in listOf(AppLang.HI, AppLang.TE, AppLang.UR)) {
            val own = Lang.coverageOwn(l)!!
            assertTrue(script(l).containsMatchIn(own))
            assertTrue(own.contains(Fmt.count(Lang.SCANNED)) && own.contains(Fmt.count(Lang.COVERED[l]!!)))
        }
    }

    // ---------------------------------------------------------------- the tables

    private fun script(l: AppLang): Regex = when (l) {
        AppLang.HI -> Regex("[\u0900-\u097F]")
        AppLang.TE -> Regex("[\u0C00-\u0C7F]")
        AppLang.UR -> Regex("[\u0600-\u06FF]")
        AppLang.EN -> Regex("[A-Za-z]")
    }

    private val others = listOf(AppLang.HI, AppLang.TE, AppLang.UR)

    @Test fun everyTableIsWhole() {
        val keys = others.associateWith { l -> Lang.rows(l).filterIndexed { i, _ -> i % 2 == 0 } }
        for (l in others) {
            val rows = Lang.rows(l)
            assertEquals("$l pairs", 0, rows.size % 2)
            val k = keys[l]!!
            assertEquals("$l doubled keys ${k.groupBy { it }.filter { it.value.size > 1 }.keys}", k.size, k.toSet().size)
            val bad = ArrayList<String>()
            for (i in rows.indices step 2) {
                val en = rows[i]; val v = rows[i + 1]
                if (v.isBlank()) bad += "empty: $en"
                if (!script(l).containsMatchIn(v)) bad += "no ${l.english} letters: $en -> $v"
                if (v.contains('!')) bad += "exclamation: $en"
                // words only: numbers stay Western digits, the same numbers, the same line breaks
                if (Regex("[\u0966-\u096F\u0C66-\u0C6F\u0660-\u0669\u06F0-\u06F9]").containsMatchIn(v)) bad += "other digits: $en"
                if (Regex("\\d+").findAll(en).map { it.value }.sorted().toList() != Regex("\\d+").findAll(v).map { it.value }.sorted().toList()) bad += "numbers differ: $en -> $v"
                if (en.count { it == '\n' } != v.count { it == '\n' }) bad += "line breaks differ: $en"
                if (v.contains('\u200E') || v.contains('\u200F')) bad += "direction mark: $en"
            }
            assertTrue("$l:\n" + bad.joinToString("\n"), bad.isEmpty())
        }
        // every key in all three tables, or the missing count said
        val all = keys.values.flatten().toSet()
        val missing = others.associateWith { l -> (all - keys[l]!!.toSet()).size }
        println("V11 keys in any table: ${all.size}; missing per table: $missing")
        for (l in others) assertTrue("$l misses ${all - keys[l]!!.toSet()}", missing[l]!! <= MISSING_ALLOWED)
    }

    @Test fun everyKeyIsTextTheAppReallyHas() {
        val lits = allLiterals()
        for (l in others) {
            val stray = Lang.rows(l).filterIndexed { i, _ -> i % 2 == 0 }.filter { it !in lits }
            assertTrue("$l keys not in the sources (a mistyped key never matches): $stray", stray.isEmpty())
        }
    }

    // ---------------------------------------------------------------- coverage (measured)

    @Test fun coverageNumbersMatchTheSources() {
        val (plain, templ) = scan()
        val n = others.associateWith { l -> Lang.words(l)!!.let { w -> plain.count { w.has(it) } } }
        println("V11 coverage: word literals with no number inside ${plain.size} (+ ${templ.size} built around numbers, kept English); " +
            "translated ${n.entries.joinToString { "${it.key.english} ${it.value}" }}; set in Lang.kt: ${Lang.SCANNED}, ${Lang.COVERED}")
        assertTrue("Lang.SCANNED ${Lang.SCANNED} vs measured ${plain.size}: update Lang.kt", abs(Lang.SCANNED - plain.size) <= plain.size / 10)
        for (l in others) {
            val c = Lang.COVERED[l]!!
            assertTrue("Lang.COVERED[$l] $c vs measured ${n[l]}: update Lang.kt", abs(c - n[l]!!) <= maxOf(1, n[l]!! / 10))
        }
        // the frame and Settings first: tab names, the Settings screen's own words, every Settings page title
        val settings = plainIn("ClearSettings.kt")
        for (l in others) {
            val w = Lang.words(l)!!
            val miss = settings.filter { !w.has(it) }
            assertTrue("$l Settings words not translated: $miss", miss.isEmpty())
        }
    }

    companion object {
        /** V11 (critic round 1): the words still English when the ratchet came in; it may only shrink. */
        private val BASELINE = File("src/test/resources/v11-untranslated.txt")

        /** Words that stay as they are in every language: units, symbols and names (Lang.kt's header). */
        private val AS_IS_WORDS = setOf(
            "bpm", "ms", "km", "m", "h", "min", "s", "kg", "kcal", "cal", "mmHg", "hPa", "dB", "Hz", "lux",
            "Air", "Fitbit", "Health", "Connect", "Google", "Drive", "Bluetooth", "Wi", "Fi", "NFC", "GPS", "GPX", "CSV",
            "TCX", "FIT", "JSON", "PDF", "QR", "USB", "BLE", "ANT", "HRV", "SpO2", "VO2", "max", "Strava", "Wear", "OS",
            "Android", "AGSL", "OAuth", "API", "Gemini", "Mapsforge", "OpenStreetMap", "ElevenLabs", "Material", "You",
        )

        /** No letters at all (numbers, symbols, a dash), or only [AS_IS_WORDS]; a name alone like "Live" is a word. */
        fun asIs(w: String): Boolean {
            val words = Regex("[A-Za-z][A-Za-z0-9]*").findAll(w).map { it.value }.toList()
            if (words.isEmpty()) return true
            if (w.trim() == "Air Live") return true
            return words.all { it in AS_IS_WORDS } && words.any { it != "max" && it != "You" && it != "Health" && it != "Air" }
        }

        fun esc(w: String): String = w.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")
        fun unesc(w: String): String {
            val b = StringBuilder()
            var i = 0
            while (i < w.length) {
                val c = w[i]
                if (c == '\\' && i + 1 < w.length) {
                    b.append(when (w[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> w[i + 1] }); i += 2
                } else { b.append(c); i++ }
            }
            return b.toString()
        }

        private val TABLES = setOf("LangHi.kt", "LangTe.kt", "LangUr.kt")

        /** Keys a table may lack against the others (0: every table holds every key). */
        const val MISSING_ALLOWED = 0

        private val src = File("src/main/java/app/small/airlive")

        /** The kit's word slots: call -> positional indexes and named arguments that carry words. */
        private val SLOTS: Map<String, Pair<List<Int>, List<String>>> = mapOf(
            "T" to (listOf(0) to listOf("text")), "SummaryCard" to (listOf(1) to listOf("title")), "Section" to (listOf(0) to listOf("title")),
            "SectionLabel" to (listOf(0) to listOf("text")), "ListRow" to (listOf(0, 1) to listOf("title", "sub")),
            "SwitchRow" to (listOf(0, 1) to listOf("title", "sub")), "DetailScreen" to (listOf(0) to listOf("title")),
            "TabScreen" to (listOf(2, 3) to listOf("headline", "sub")), "Headline" to (listOf(0, 1) to listOf("text", "sub")),
            "FilledButton" to (listOf(0) to listOf("text")), "TonalButton" to (listOf(0) to listOf("text")),
            "OutlinedButton" to (listOf(0) to listOf("text")), "TextButton" to (listOf(0) to listOf("text")),
            "Chip" to (listOf(0) to listOf("text")), "ChoiceChips" to (listOf(0) to listOf("options")),
            "Segmented" to (listOf(0) to listOf("options")), "Note" to (listOf(0) to listOf("text")),
            "EmptyBlock" to (listOf(0) to listOf("text")), "StatusPill" to (listOf(1) to listOf("word")),
            "EmptyOrWait" to (listOf(0) to listOf("text")), "WaitBlock" to (listOf(0) to listOf("text")),
            "CardAction" to (listOf(0) to listOf("label")), "Label" to (listOf(0) to listOf("text")),
            "Empty" to (listOf(0) to listOf("text")), "Off" to (listOf(0) to listOf("text")),
        )
        private val OK_CALLS = setOf("listOf", "arrayOf", "setOf", "Pair", "to")

        private fun files(prefix: String = ""): List<File> =
            src.listFiles { f -> f.name.endsWith(".kt") && f.name.startsWith(prefix) }!!.sortedBy { it.name }

        /** The screens' sources the scan reads: the CLEAR screens and (6.0.1, critic C-4) the bug button's sheet. */
        private fun screenFiles(): List<File> = files("Clear") + files("Bug")

        /** The word literals of the CLEAR screens: (with no number or value inside, built around one). */
        fun scan(only: String? = null): Pair<Set<String>, Set<String>> {
            val plain = LinkedHashSet<String>(); val templ = LinkedHashSet<String>()
            val fs = screenFiles().filter { only == null || it.name == only }
            assertTrue("the sources are where the test looks", fs.isNotEmpty())
            for (f in fs) {
                val s = f.readText()
                for ((name, slot) in SLOTS) {
                    for (m in Regex("\\b$name\\(").findAll(s)) {
                        val before = s.substring(maxOf(0, m.range.first - 12), m.range.first)
                        if (before.endsWith("fun ") || before.endsWith("class ")) continue
                        if (before.endsWith(".") && !before.endsWith("CardState.")) continue
                        if ((name == "Empty" || name == "Off") && !before.endsWith("CardState.")) continue
                        val al = args(s, m.range.last + 1)
                        val pick = ArrayList<String>()
                        al.forEachIndexed { k, a ->
                            val nm = Regex("^([a-z][A-Za-z0-9]*)\\s*=(?!=)").find(a)
                            if (nm != null) { if (nm.groupValues[1] in slot.second) pick += a.substring(nm.range.last + 1).trim() }
                            else if (k in slot.first) pick += a
                        }
                        for (a in pick) for ((t, tm) in literals(a)) if (tm) templ += t else plain += t
                    }
                }
            }
            plain.removeAll(templ)
            return plain to templ
        }

        fun plainIn(file: String): Set<String> = scan(file).first

        /** Every whole string literal with no template in the app's sources (decoded). Round 6 C-150: the three tables
         *  are left out, or every key would match itself and the dead-key check could never fail. */
        fun allLiterals(): Set<String> {
            val out = HashSet<String>()
            for (f in files().filter { it.name !in TABLES }) {
                val s = f.readText()
                var i = 0
                while (i < s.length) {
                    val c = s[i]
                    if (c == '/' && i + 1 < s.length && s[i + 1] == '/') { i = s.indexOf('\n', i).let { if (it < 0) s.length else it }; continue }
                    if (c == '/' && i + 1 < s.length && s[i + 1] == '*') { i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 }; continue }
                    if (c == '\'') { i = skipChar(s, i); continue }
                    if (c == '"') {
                        val (text, tm, end) = readLiteral(s, i)
                        if (!tm) out += text
                        i = end
                        continue
                    }
                    i++
                }
            }
            return out
        }

        private fun skipChar(s: String, i: Int): Int {
            var j = i + 1
            while (j < s.length && s[j] != '\'') { if (s[j] == '\\') j++; j++ }
            return j + 1
        }

        /** The literal starting at [i] (a quote): its text, whether it has a template, and the index after it. */
        private fun readLiteral(a: String, i: Int): Triple<String, Boolean, Int> {
            if (a.startsWith("\"\"\"", i)) {
                val j = a.indexOf("\"\"\"", i + 3)
                return Triple("", true, if (j < 0) a.length else j + 3)
            }
            val b = StringBuilder()
            var tm = false
            var j = i + 1
            while (j < a.length) {
                val d = a[j]
                if (d == '\\') {
                    val e = a[j + 1]
                    if (e == 'u') { b.append(a.substring(j + 2, j + 6).toInt(16).toChar()); j += 6; continue }
                    b.append(when (e) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; 'b' -> '\b'; else -> e }); j += 2; continue
                }
                if (d == '$' && j + 1 < a.length && (a[j + 1] == '{' || a[j + 1].isLetter() || a[j + 1] == '_')) {
                    tm = true
                    if (a[j + 1] == '{') {
                        var k = j + 2; var lvl = 1
                        while (k < a.length && lvl > 0) {
                            when (a[k]) {
                                '{' -> lvl++
                                '}' -> lvl--
                                '"' -> { k++; while (k < a.length && a[k] != '"') { if (a[k] == '\\') k++; k++ } }
                            }
                            k++
                        }
                        b.append('\u0000'); j = k; continue
                    }
                    b.append('\u0000'); j++; continue
                }
                if (d == '"') break
                b.append(d); j++
            }
            return Triple(b.toString(), tm, j + 1)
        }

        /** The whole literals in one argument's source (not inside another call, not joined with +). */
        private fun literals(a: String): List<Pair<String, Boolean>> {
            val res = ArrayList<Pair<String, Boolean>>()
            val ctx = ArrayList<String?>()
            var i = 0
            while (i < a.length) {
                val c = a[i]
                if (c == '"') {
                    val (text, tm, end) = readLiteral(a, i)
                    if (a.startsWith("\"\"\"", i)) { i = end; continue }
                    val before = a.substring(0, i).trimEnd()
                    val after = a.substring(end).trimStart()
                    val plus = before.endsWith("+") || after.startsWith("+") || after.startsWith(".")
                    val inside = ctx.any { it != null && it !in OK_CALLS }
                    if (!plus && !inside && text.any { it in 'A'..'Z' || it in 'a'..'z' }) res += text to tm
                    i = end
                    continue
                }
                when (c) {
                    '(' -> ctx += Regex("([A-Za-z_][A-Za-z0-9_]*)\\s*$").find(a.substring(0, i))?.groupValues?.get(1) ?: ""
                    '{', '[' -> ctx += null
                    ')', '}', ']' -> if (ctx.isNotEmpty()) ctx.removeAt(ctx.size - 1)
                }
                i++
            }
            return res
        }

        /** The top-level arguments from [start] (just after the open paren) to its close (ExplainTest's walk). */
        private fun args(s: String, start: Int): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            val stack = ArrayList<Char>()
            var depth = 1
            var i = start
            while (i < s.length && depth > 0) {
                val c = s[i]
                val top = stack.lastOrNull()
                if (top == '"') {
                    cur.append(c)
                    when {
                        c == '\\' -> { cur.append(s[i + 1]); i++ }
                        c == '"' -> stack.removeAt(stack.size - 1)
                        c == '$' && s[i + 1] == '{' -> { stack += '$'; cur.append('{'); i++ }
                    }
                } else if (top == '$' || top == '{') {
                    cur.append(c)
                    when (c) {
                        '"' -> stack += '"'
                        '{' -> stack += '{'
                        '}' -> stack.removeAt(stack.size - 1)
                    }
                } else {
                    when (c) {
                        '"' -> { stack += '"'; cur.append(c) }
                        '(', '[', '{' -> { depth++; cur.append(c) }
                        ')', ']', '}' -> { depth--; if (depth > 0) cur.append(c) }
                        ',' -> if (depth == 1) { out += cur.toString().trim(); cur.clear() } else cur.append(c)
                        else -> cur.append(c)
                    }
                }
                i++
            }
            if (cur.isNotBlank()) out += cur.toString().trim()
            return out
        }
    }

    // ---------------------------------------------------------------- critic round 1, P-7 (V11): no new English-only words

    /**
     * Every word literal the CLEAR screens draw is in all three tables, or allowed as it is (numbers, symbols, units and
     * names: [AS_IS]), or listed in src/test/resources/v11-untranslated.txt (what was still English when this test came
     * in; the list may only shrink). A new screen word with no Hindi, Telugu and Urdu fails here; a listed word that is
     * now translated or gone fails too, so the list stays true. The whole list, with the file each word is in, goes to
     * build/tmp (v11-untranslated.tsv).
     */
    @Test fun everyScreenWordIsInAllThreeTablesOrListed() {
        val tables = others.map { Lang.words(it)!! }
        val missing = java.util.TreeMap<String, String>()
        for (f in screenFiles()) for (w in scan(f.name).first) {
            if (asIs(w) || tables.all { it.has(w) }) continue
            missing.putIfAbsent(w, f.name)
        }
        val report = File(System.getProperty("java.io.tmpdir"), "v11-untranslated.tsv")
        report.writeText(missing.entries.joinToString("\n") { "${it.value}\t${esc(it.key)}" }, Charsets.UTF_8)
        val listed = BASELINE.readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("#") }.map { unesc(it) }.toSet()
        val new = missing.keys - listed
        assertTrue("${new.size} screen words with no Hindi, Telugu or Urdu row (add them to LangHi/Te/Ur.kt; list in $report):\n" +
            new.take(40).joinToString("\n") { "${missing[it]}: $it" }, new.isEmpty())
        val stale = listed - missing.keys
        assertTrue("${stale.size} listed words now translated or gone (take them off v11-untranslated.txt):\n" +
            stale.take(40).joinToString("\n"), stale.isEmpty())
        println("V11 still English: ${missing.size} screen words (listed), allowed as they are: units, numbers and names")
    }

    /**
     * 6.0.1 critic C-4 / P-601-4: every word the bug button's sheet draws, the share sheet's title and the descriptions read
     * aloud are in all three tables (none listed as still English), and Settings says move, not remove, in Hindi and Urdu.
     */
    @Test fun theBugSheetIsWhollyTranslated() {
        val words = files("Bug").flatMap { scan(it.name).first }.toSet()
        assertTrue("the scan reads the bug sheet: $words", "Report a problem" in words && "Send" in words && "Sending…" in words &&
            "What went wrong? (optional)" in words && "No picture this time: the note and the line still go" in words)
        val said = words + "Send the report" + "The picture of the page that goes with the report"
        for (l in others) {
            val w = Lang.words(l)!!
            val miss = said.filter { !w.has(it) }
            assertTrue("$l bug sheet words not translated: $miss", miss.isEmpty())
        }
        // round 2 (P-601-6): the line says how to dock (push it flat against the edge) and how to undock (drag the tab in)
        val settings = "A small button on every page: tap it to send a picture of the page and a note through the share sheet. Hold it, then drag it anywhere. Push it flat against a side edge to dock it there as a thin tab; hold the tab and drag it in to bring the button back."
        assertTrue("Settings has the line", "ClearSettings.kt" in screenFiles().map { it.name } && settings in scan("ClearSettings.kt").first)
        assertTrue(Lang.words(AppLang.HI)!![settings].contains("खिसकाने के लिए"))
        assertTrue(Lang.words(AppLang.UR)!![settings].contains("جگہ بدلنے کے لیے"))
        for (l in listOf(AppLang.HI, AppLang.UR)) assertFalse("$l says remove", Lang.words(l)!![settings].let { it.contains("हटाने") || it.contains("ہٹانے") })
    }

    @Test fun unitsNumbersAndNamesStayAsTheyAre() {
        assertTrue(asIs("bpm") && asIs("–") && asIs("Health Connect") && asIs("VO2 max") && asIs("12:30") && asIs("Air Live"))
        assertFalse(asIs("Steps") || asIs("Heart rate") || asIs("Live"))
    }

    @Test fun theScanFindsTheKitSlots() {
        val (plain, templ) = scan("ClearSettings.kt")
        assertTrue("Rolling numbers" in plain)
        assertTrue("Phones that cannot set the vibration's strength tick at each step instead." in plain)
        assertFalse(plain.any { it.contains('\u0000') })
        assertTrue(templ.any { it.startsWith("Air Live") || it.contains('\u0000') })
    }
}
