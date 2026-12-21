package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.roundToInt

/** 4.6 W6, W9, W10, W11, W12: the explanation layer, on made-up data, and source walks so no card or sheet is missed. */
class ExplainTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 20)

    // ------------------------------------------------------------ the source walks

    private val src = File("src/main/java/app/small/airlive")

    /** Each call of [name]( in the app's sources: file, line and its top-level arguments as source text. */
    private fun calls(name: String): List<Triple<String, Int, List<String>>> {
        val out = ArrayList<Triple<String, Int, List<String>>>()
        val files = src.listFiles { f -> f.name.endsWith(".kt") }!!.sortedBy { it.name }
        assertTrue("the sources are where the test looks", files.size > 50)
        val re = Regex("\\b$name\\(")
        for (f in files) {
            val s = f.readText()
            for (m in re.findAll(s)) {
                val before = s.substring(maxOf(0, m.range.first - 6), m.range.first)
                if (before.endsWith("fun ") || before.endsWith("class ") || before.endsWith(".")) continue
                out += Triple(f.name, s.substring(0, m.range.first).count { it == '\n' } + 1, args(s, m.range.last + 1))
            }
        }
        return out
    }

    /** The top-level arguments from [start] (just after the open paren) to its close, strings and templates skipped. */
    private fun args(s: String, start: Int): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        val stack = ArrayList<Char>() // '"' in a string, '$' in a template, '{' a brace inside a template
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

    /** The constant start of a string literal argument (up to a template or an escape); null = not a literal. */
    private fun literalStart(a: String): String? {
        if (!a.startsWith("\"")) return null
        val b = StringBuilder()
        for (c in a.substring(1)) { if (c == '"' || c == '$' || c == '\\') break; b.append(c) }
        return b.toString()
    }

    @Test fun everyCardHasASourceTagAndASumOrAReason() {
        val cards = calls("SummaryCard")
        assertTrue(cards.size >= 60)
        val missing = ArrayList<String>()
        for ((f, line, a) in cards) {
            val t = a.getOrNull(1) ?: continue
            if (!t.startsWith("\"")) { missing += "$f:$line title is not a literal: $t"; continue }
            val title = t.removeSurrounding("\"")
            if (Sources.card(title) == null) missing += "$f:$line \"$title\" has no source tag"
            if (title !in Sums.OF && title !in Sums.NONE) missing += "$f:$line \"$title\" has neither a sum nor a reason"
            if (title in Sums.OF && title in Sums.NONE) missing += "$f:$line \"$title\" is in both lists"
        }
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
        // no stale entries: every listed title is a card in the app
        val titles = cards.mapNotNull { it.third.getOrNull(1)?.removeSurrounding("\"") }.toSet()
        assertEquals(emptySet<String>(), Sources.CARDS.keys - titles)
        assertEquals(emptySet<String>(), (Sums.OF + Sums.NONE.keys) - titles)
    }

    /** 5.2 B7 (W6): every worked-out card carries Solid / Thin from the state or its own call, or is named with why not. */
    @Test fun everyWorkedOutCardCarriesAWordOrAReason() {
        val cards = calls("SummaryCard")
        val bad = ArrayList<String>()
        val worked = HashSet<String>()
        for ((f, line, a) in cards) {
            val title = a.getOrNull(1)?.takeIf { it.startsWith("\"") }?.removeSurrounding("\"") ?: continue
            val lists = listOf(Marks.OF, Marks.SITE, Marks.NONE).count { title in it }
            if (Sources.card(title) != Src.WORKED) {
                if (lists > 0) bad += "$f:$line \"$title\" is not worked out but has a W6 entry"
                continue
            }
            worked += title
            if (lists != 1) bad += "$f:$line \"$title\" is in $lists of OF / SITE / NONE"
            // a named basis argument (a comment line may sit before it)
            val passes = a.any { Regex("(^|\\n)\\s*basis\\s*=").containsMatchIn(it) }
            if (title in Marks.SITE && !passes) bad += "$f:$line \"$title\" is a SITE card but passes no basis"
            if (title !in Marks.SITE && passes) bad += "$f:$line \"$title\" passes a basis but is not a SITE card"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        // no stale entries, and every id has its limits
        assertEquals(emptySet<String>(), (Marks.OF.keys + Marks.SITE.keys + Marks.NONE.keys) - worked)
        assertEquals(emptySet<String>(), (Marks.OF.values + Marks.SITE.values).toSet() - Bases.LIMITS.keys)
        assertTrue("most worked-out cards carry a word: ${Marks.OF.size + Marks.SITE.size} of ${worked.size}", Marks.OF.size + Marks.SITE.size >= 20)
    }

    @Test fun cardsHideUnderTheSharedLimitsAndSayTheirWord() {
        // Friday 20 Mar: the week is 9 to 15 March; steps on 3 of its days = hidden, on 5 = Thin
        val week = (9..15).map { LocalDate.of(2026, 3, it) }
        fun st(n: Int) = UiState(ins = Ins(today, year = week.mapIndexed { k, d -> DayRec(d, steps = if (k < n) 7000 else null) }))
        assertEquals("Not shown: 3 of 4 days of that week needed", Bases.hide("Your week", st(3)))
        assertNull(Bases.hide("Your week", st(5)))
        assertEquals(Word.THIN, Marks.of("Your week", st(5))!!.word)
        assertEquals("Thin, 5 days of that week", Marks.talk(Marks.of("Your week", st(5))))
        assertEquals(Word.SOLID, Marks.of("Your week", st(7))!!.word)
        // a SITE card hands its own count: under its own limit it hides with the same words, else Thin or Solid
        assertEquals("Not shown: 3 of 5 times needed", Bases.hide("After effects", st(7), Bases.at("after", 3)))
        assertEquals(Word.THIN, Bases.at("after", 6).word)
        assertEquals("Solid", Bases.at("pace", Usual8.WEEKS).word.word)
        assertEquals("Thin: Solid from 3 weigh-ins", Bases.at("weight", 2).why)
        assertNull(Marks.talk(Bases.at("two", 3)))
        // a card with no word, and a band reading, never hide
        assertNull(Marks.of("Hourly circuit", st(0)))
        assertNull(Bases.hide("Steps", st(0)))
        // Stress: the score's parts when there is a score (never the worn-hours words), else today's worn hours
        val sc = SleepScore(70, listOf(Part("A", 10, 30, ""), Part("B", 10, 30, ""), Part("C", 10, 40, "")), today)
        val scored = UiState(ins = Ins(today, stressScore = sc, stressToday = 12, wear = listOf(WearDay(today, 60, emptyList(), 600))))
        assertEquals(3, Marks.of("Stress", scored)!!.have)
        assertNull(Bases.hide("Stress", scored))
    }

    @Test fun everyInfoSheetIsANumberOrAFeature() {
        val infos = calls("InfoText")
        assertTrue(infos.size >= 120)
        val missing = ArrayList<String>()
        for ((f, line, a) in infos) {
            val named = a.firstOrNull { it.startsWith("what =") }?.removePrefix("what =")?.trim()
            val what = named ?: a.firstOrNull { !Regex("^[a-z]+ =").containsMatchIn(it) } ?: continue
            val lit = literalStart(what)
            if (lit == null) {
                // made at run time: the history screens (numberInfo) and a gap's sheet (gapInfo) are checked below
                if (f != "NumberDetail.kt" && !(f == "ClearHeartData.kt" && a.any { it.startsWith("title = \"No band data ") })) missing += "$f:$line what is not a literal"
                continue
            }
            val info = InfoText(what = lit + "\u0000", how = "", from = "")
            val num = Explain.NUMS.firstOrNull { n -> n.whats.any { lit.startsWith(it) } }
            val feat = Explain.feature(info)
            if (num == null && feat == null) missing += "$f:$line \"${lit.take(50)}\""
            if (num != null && feat != null) missing += "$f:$line \"${lit.take(50)}\" is both a number and a feature"
        }
        assertTrue("sheets with no W12 lines:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    @Test fun everyHistoryScreenFindsItsNumber() {
        for (def in Metrics.byKey.values) {
            val n = Explain.num(numberInfo(def, 50.0, 40.0 to 60.0))
            assertNotNull(def.key, n)
            assertTrue(def.key, n!!.not.isNotBlank() && n.weak.isNotBlank())
            // and by its key alone (the (i) on the screen's top bar)
            assertNotNull(def.key, Explain.num(InfoText("x", "", "", key = def.name)))
        }
        // the scores name their method
        for (k in Metrics.SCORES) assertNotNull(k, Methods.of(k))
    }

    @Test fun aGapSheetIsAFeature() {
        val g = InfoText(title = "No band data 10:00–10:40", what = "40 min with no heart readings (band off).", how = "", from = "")
        assertNull(Explain.num(g))
        assertNotNull(Explain.feature(g))
    }

    @Test fun numbersMatchTheirOwnSheetsNotOthers() {
        assertEquals("readiness", Explain.num(InfoText("How ready your body is for effort today, a score out of 100 each morning.", "", ""))?.id)
        assertEquals("sleepScore", Explain.num(InfoText("Our own sleep score out of 100, from five parts of the night.", "", ""))?.id)
        assertEquals("readiness", Explain.num(InfoText("Readiness, a score out of 100 for each day.", "", ""))?.id)
        // a key that is not a number's key finds nothing; the start of "what" wins over the key
        assertNull(Explain.num(InfoText("Something else.", "", "", key = "Heart all day")))
        assertEquals("dayHeart", Explain.num(InfoText("Your heart rate across the day, or any span", "", "", key = "Readiness"))?.id)
        // ids are unique, texts are plain (no exclamation marks, no game words)
        assertEquals(Explain.NUMS.size, Explain.NUMS.map { it.id }.toSet().size)
        for (n in Explain.NUMS) for (t in listOf(n.not, n.weak)) {
            assertFalse(n.id, t.contains('!'))
            assertFalse(n.id, Regex("\\b(level|points|XP)\\b").containsMatchIn(t))
            assertTrue(n.id, t.endsWith("."))
        }
    }

    @Test fun tagsAreTheFourWords() {
        // 4.11 I3 adds a fifth: a strap you paired yourself
        assertEquals(setOf("Band live", "Band synced", "Phone", "Worked out", "Strap live"), Src.entries.map { it.word }.toSet())
        assertEquals("Worked out", cardTagWord("Readiness"))
        assertEquals("Band live", cardTagWord("Heart now"))
        assertNull(cardTagWord("Not a card"))
        assertEquals(Src.SYNCED, Sources.series(Metrics.byKey.getValue("rest")))
        assertEquals(Src.WORKED, Sources.series(Metrics.byKey.getValue("readiness")))
        assertEquals(Src.WORKED, Sources.series(Metrics.byKey.getValue("beats")))
        assertEquals(Src.PHONE, Sources.series(Metrics.byKey.getValue("lab.jump")))
    }

    // ------------------------------------------------------------ W9 methods

    @Test fun methodVersionsCountUpAndNameTheHistory() {
        for (m in Methods.all) {
            assertEquals(m.key, (1..m.log.size).toList(), m.log.map { it.v })
            assertEquals(m.key, m.log.map { it.date }.sorted(), m.log.map { it.date })
        }
        assertEquals(Methods.all.sumOf { it.v }, Methods.ALG)
        // more than the 1 of 3.4-4.5: the first 4.6 start works the history out again
        assertTrue(Methods.ALG > 1)
        assertEquals("Method v2 since 9 Dec 2026 (4.6): " + Methods.of("readiness")!!.now.what + ".", Methods.line(Methods.of("readiness")!!))
    }

    @Test fun reworksAreLoggedOnceTheFolderIsKnown() {
        val d = tmp.newFolder("trust")
        Methods.attach(tmp.newFolder("before")) // reworks other tests left waiting (ScoreHistory.load in HistoryTest)
        Methods.logDir = null
        Methods.reworked(tmp.root, 1, LocalDate.of(2026, 12, 9))
        assertFalse(File(d, Methods.LOG).exists())
        Methods.attach(d)
        assertEquals(listOf(Rework(LocalDate.of(2026, 12, 9), 1, Methods.ALG)), Methods.read(d))
        Methods.reworked(tmp.root, null, LocalDate.of(2026, 12, 10))
        val all = Methods.read(d)
        assertEquals(2, all.size)
        assertNull(all[1].from)
        // the rework that brought readiness v2 (dated 9 Dec) in: the first on or after that day
        assertEquals(LocalDate.of(2026, 12, 9), Methods.reworkFor(Methods.of("readiness")!!, all)?.date)
        assertNull(Methods.reworkFor(Methods.of("readiness")!!, listOf(Rework(LocalDate.of(2026, 12, 1), 0, 1))))
        assertNull(Rework.parse("not a line"))
        Methods.logDir = null
    }

    @Test fun scoreHistoryNamesItsFileFromTheMethods() {
        val h = ScoreHistory(tmp.root)
        File(tmp.root, "scores-v1.csv").writeText("2026-01-01,readiness=50.0000\n")
        assertFalse(h.load())
        assertFalse(File(tmp.root, "scores-v1.csv").exists())
        assertEquals(Methods.ALG, ScoreHistory.ALG)
    }

    // ------------------------------------------------------------ W6 basis

    @Test fun limitsGiveTheWord() {
        val l = Limits(7, 14, "nights", 30)
        assertEquals(Word.HIDDEN, Bases.word(6, l))
        assertEquals(Word.THIN, Bases.word(7, l))
        assertEquals(Word.THIN, Bases.word(13, l))
        assertEquals(Word.SOLID, Bases.word(14, l))
        assertEquals(Word.THIN, Bases.word(20, l, "not shared last night: skin temperature"))
        val b = Bases.make("readiness", 21, Src.SYNCED)
        assertEquals("Solid · 21 of the last 30 nights · 9 missing · Band synced", b.line())
        assertEquals("Not shown: 4 of 7 nights needed", Bases.make("readiness", 4, Src.SYNCED).why)
        assertEquals("21 of the last 30 nights · 9 missing · Band synced", b.facts())
        // parts and readings read as what they are, not as nights
        val parts = Bases.make("stressScore", 3, Src.WORKED)
        assertEquals("3 of 3 parts · Worked out", parts.facts())
        assertEquals("Solid: all 3 parts", parts.why)
        val vo2 = Bases.make("fitAge", 4, Src.SYNCED)
        assertEquals("4 VO2 max readings in the last 30 days · Band synced", vo2.facts())
        assertEquals("Solid: 1+ VO2 max readings in the last 30 days", vo2.why)
    }

    private fun days(n: Int, f: (Int, LocalDate) -> DayRec): List<DayRec> = (n - 1 downTo 0).map { k -> today.minusDays(k.toLong()).let { f(k, it) } }

    private fun night(d: LocalDate, bedHour: Int, bedMin: Int, asleep: Int): Sleep {
        val start = d.minusDays(1).atTime(bedHour, bedMin).atZone(zone).toInstant()
        return Sleep(start, start.plusSeconds((asleep + 20) * 60L), asleep, 80, asleep - 180, 100, 20)
    }

    private fun sampleDays(n: Int = 30) = days(n) { k, d ->
        DayRec(d, steps = 6000 + (k * 731) % 6000, distM = 4000.0 + k * 50, rest = 58.0 + (k * 7) % 5, hrv = 40.0 + (k * 3) % 9,
            breath = 14.0 + (k % 3) * 0.2, skin = if (k % 4 == 0) 0.1 else -0.1, vo2 = if (k % 5 == 0) 44.0 + k * 0.05 else null,
            night = night(d, 22 + (k % 3) / 2, (k * 17) % 60, 400 + (k * 13) % 90))
    }

    @Test fun readinessBasisCountsNightsAndMissingParts() {
        val ds = sampleDays().map { if (it.date == today) it.copy(skin = null) else it }
        val r = Insights.readiness(ds, today, 480)!!
        val s = UiState(ins = Ins(today, readiness = r, baseNights = r.nights, year = ds))
        val b = Bases.of("readiness", s)!!
        assertEquals(r.nights, b.have)
        assertEquals(Word.THIN, b.word)
        assertTrue(b.why, b.why.contains("skin temperature"))
        // too few nights: hidden with the count, and the card says why (W6 thin guard)
        val thin = UiState(ins = Ins(today, readiness = null, baseNights = 4))
        assertEquals(Word.HIDDEN, Bases.of("readiness", thin)!!.word)
        assertEquals("Not shown: 4 of 7 nights needed", Bases.hide("Readiness", thin))
        assertNull(Bases.hide("Readiness", s))
        // a band reading is never hidden
        assertNull(Bases.hide("Resting heart rate", thin))
    }

    @Test fun stressMinutesHideOnTooFewWornHours() {
        val few = UiState(ins = Ins(today, stressToday = 12, wear = listOf(WearDay(today, 100, emptyList(), 600))))
        assertEquals("Not shown: 1 h of band wear today so far; stressed minutes need 3 h", Bases.hide("Stress", few))
        val enough = UiState(ins = Ins(today, stressToday = 12, wear = listOf(WearDay(today, 400, emptyList(), 600))))
        assertNull(Bases.hide("Stress", enough))
    }

    @Test fun historyBasisCountsTheDaysBehindTheUsual() {
        val def = Metrics.byKey.getValue("rest")
        val v = DoubleArray(40) { if (it % 3 == 0) Double.NaN else 58.0 }
        val b = Bases.series(SeriesData(def, today.minusDays(39), v), def)!!
        assertEquals(20, b.have) // the 30 days before the newest: 20 with a value
        assertEquals(Word.SOLID, b.word)
        assertEquals(Src.SYNCED, b.src)
        val few = DoubleArray(40) { if (it < 34) Double.NaN else 58.0 }
        assertEquals(Word.HIDDEN, Bases.series(SeriesData(def, today.minusDays(39), few), def)!!.word)
    }

    // ------------------------------------------------------------ W11 sums: each result is the line's own number

    @Test fun readinessSumIsTheScore() {
        val ds = sampleDays()
        val r = Insights.readiness(ds, today, 480)!!
        val sum = Sums.readiness(r)
        assertEquals("${r.score}", sum.result)
        assertEquals(r.parts.size + 2, sum.lines.size)
    }

    @Test fun sleepScoreSumIsTheScore() {
        val n = night(today, 23, 10, 430)
        val sc = Insights.sleepScore(n, today, 480, listOf(660, 690, 700, 680), 0.12, zone)
        assertEquals("${sc.score}", Sums.score("Sleep score", sc, 0).result)
        // fewer parts: still the function's own rounding
        val sc2 = Insights.sleepScore(n.copy(deep = null), today, 480, emptyList(), null, zone)
        assertEquals("${sc2.score}", Sums.score("Sleep score", sc2, 0).result)
    }

    @Test fun stressScoreSumIsTheScore() {
        val ds = sampleDays()
        val sc = Insights.sleepScore(ds.last().night!!, today, 480, emptyList(), null, zone)
        val ss = Insights.stressScore(ds, today, Load(listOf(100, 120, 110, 100, 130), 130, 115, 130.0 / 115, "STEADY", 30), sc, null)!!
        assertEquals("${ss.score}", Sums.score("Stress score", ss, 1).result)
    }

    @Test fun heartNowSumIsTheZoneAndReserve() {
        val z = Zones(40, 60)
        val sum = Sums.heartNow(131, z)
        assertEquals("zone ${z.zoneOf(131)} · ${Fmt.pct(z.hrr(131))} of reserve", sum.result)
        assertTrue(sum.lines[0], sum.lines[0].contains("220 − your age 40 = 180"))
        assertTrue(Sums.heartNow(131, Zones(40, 60, 190)).lines[0].contains("measured 190"))
    }

    @Test fun percentileWordsAreStatsPctl() {
        val v = listOf(55.0, 56.0, 56.0, 57.0, 58.0, 58.0, 59.0, 60.0, 61.0, 63.0)
        for (p in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) assertEquals(Stats.pctl(v, p), Sums.pctlWords(v, p).second, 1e-9)
        assertEquals(Stats.pctl(listOf(60.0), 0.25), Sums.pctlWords(listOf(60.0), 0.25).second, 1e-9)
    }

    @Test fun restingSumIsTheCardLine() {
        val pts = (1..20).map { DayPoint(today.minusDays(it.toLong()), 55.0 + it % 6) }
        val norm = Stats.norm(pts.map { it.value })!!
        for (r in listOf(50.0, 57.0, 64.0)) {
            val sum = Sums.restVsUsual(r, pts + DayPoint(today, r), today, emptySet())!!
            assertEquals(Fmt.vsUsual(r, norm.lo, norm.hi), sum.result)
        }
        // a tagged day is left out of the usual (W2), as Ins.bands leaves it out
        val tagged = setOf(today.minusDays(1), today.minusDays(2))
        val n2 = Stats.norm(pts.filter { it.date !in tagged }.map { it.value })!!
        assertEquals(Fmt.vsUsual(64.0, n2.lo, n2.hi), Sums.restVsUsual(64.0, pts, today, tagged)!!.result)
        assertNull(Sums.restVsUsual(60.0, pts.take(3), today, emptySet()))
    }

    @Test fun hrvSumIsTheSevenNightAverage() {
        val ds = (0 until 70).map { k -> DayRec(today.minusDays(k.toLong()), hrv = 40.0 + (k * 5) % 11) }.reversed()
        val hs = Insights.hrvStatus(ds, today)!!
        val sum = Sums.hrv7(hs, Ins(today, hrvStatus = hs, year = ds))
        assertEquals("${hs.avg7.roundToInt()} ms", sum.result)
        assertTrue(sum.lines[1], sum.lines[1].endsWith("= ${Fmt.num(hs.avg7, 1)} ms"))
    }

    @Test fun debtSumReplaysTheNights() {
        val ds = sampleDays(14)
        val d = Insights.debt(ds, today, 480)!!
        val sum = Sums.debt(d, Ins(today, debt = d, year = ds))
        assertEquals(Fmt.dur(d.owed), sum.result)
        assertEquals(d.nights + 2, sum.lines.size)
        assertTrue(sum.lines[d.nights], sum.lines[d.nights].endsWith("owed ${Fmt.dur(d.owed)}"))
    }

    @Test fun rhythmSumIsTheSpread() {
        val ds = sampleDays()
        val r = Insights.rhythm(ds, today, zone)!!
        assertEquals("±${r.bedSd} min", Sums.rhythm(r).result)
    }

    @Test fun fitnessSumIsTheFitnessAge() {
        val ds = sampleDays()
        val f = Insights.fitness(ds, today, 40)!!
        assertEquals("fitness age ${f.fitAge}", Sums.fitness(f)!!.result)
        // out of the 18-90 range: the sum says it was kept inside
        val low = Fitness(20.0, null, null, null, 90, 10)
        assertTrue(Sums.fitness(low)!!.lines[1].contains("kept between 18 and 90: 90"))
    }

    @Test fun weightSumIsTheWeeklyRate() {
        val ws = (0 until 24 step 2).map { Weigh(today.minusDays(it.toLong()), 80.0 - (24 - it) * 0.05 + (it % 4) * 0.2, false) }
        val w = BurnMath.weight(ws, today, null)!!
        val sum = Sums.weight(w, today)!!
        assertEquals("${Fmt.change(w.perWeek!!, 1, "kg")} a week", sum.result)
        assertTrue(sum.lines.last(), sum.lines.last().endsWith("= ${Fmt.change(w.perWeek!!, 1, "kg")} a week"))
    }

    @Test fun lightsOutSumIsTheOpportunity() {
        val now = today.atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
        val alarm = today.plusDays(1).atTime(6, 30).atZone(zone).toInstant().toEpochMilli()
        val o = Eve.opportunity(alarm, 450, Fall(14, true, 5), null, 0, now, zone)!!
        val sum = Sums.lightsOut(o, zone)
        assertEquals(Eve.clock(o.lightsOut, zone), sum.result)
        assertEquals("06:30 − 7 h 30 m − 14 min = 22:46", sum.lines.last())
        assertEquals(o.wakeAt - (o.need + 14) * 60_000L, o.lightsOut)
    }

    @Test fun helpsSumIsTheTopLink() {
        val h = Helps(listOf(Link("a workout day", "deep sleep", 82.0, 70.0, 9, 12, "min"), Link("late activity", "deep sleep", 71.0, 72.0, 6, 15, "min")), 40)
        val sum = Sums.helps(h)!!
        assertEquals(Fmt.change(12.0, 0, "min"), sum.result)
        assertNull(Sums.helps(Helps(emptyList(), 10)))
    }

    @Test fun trendSumsCountTheirDays() {
        val ds = sampleDays(10)
        val ins = Ins(today, year = ds, story = Story(today.minusDays(6), today, emptyList(), null, null, "", true))
        val wk = Sums.week(ins, UiState(ins = ins), java.time.ZoneId.systemDefault())!!
        val over = ds.filter { !it.date.isBefore(today.minusDays(6)) }.count { (it.steps ?: 0) >= 10_000 }
        // round 6 C-149: today is not over, so it counts only once it reaches its goal
        val todayIn = (ds.single { it.date == today }.steps ?: 0) >= 10_000
        assertEquals("$over of ${if (todayIn) 7 else 6}", wk.result)
        val big = Sums.big(Ins(today, year = ds))!!
        assertEquals("${Fmt.num(ds.sumOf { it.distM!! } / 1000, 1)} km", big.result)
        val rec = Records(null, null, null, null, Triple(today.minusDays(5), today.minusDays(3), 3), 2, 10)
        // round 6 C-149: the run the Records page shows (its days' merged steps at their goal, today only once met)
        val n = Insights.records(ds, today, goal = 10_000)!!.current
        assertEquals("${if (n > 0) n else 3} days", Sums.records(rec, Ins(today, year = ds)).result)
    }

    @Test fun cardsFindTheirSums() {
        val ds = sampleDays()
        val r = Insights.readiness(ds, today, 480)!!
        val s = UiState(ins = Ins(today, readiness = r, year = ds), bpm = 120, age = 40, restTyped = 60)
        val now = today.atTime(19, 0).atZone(zone).toInstant()
        assertEquals("${r.score}", Sums.card("Readiness", s, now, zone)!!.result)
        assertNotNull(Sums.card("Heart now", s, now, zone))
        assertNull(Sums.card("Sleep debt", s, now, zone)) // no debt in this made-up state
        assertNull(Sums.card("Go to a day", s, now, zone))
        // every number with a card names a card that has a sum or a reason
        for (n in Explain.NUMS) n.card?.let { assertTrue(it, it in Sums.OF || it in Sums.NONE) }
    }

    @Test fun privacyParagraphSaysWhatIsKept() {
        assertTrue(TrustText.PRIVACY.contains("private storage"))
        assertFalse(TrustText.PRIVACY.contains('!'))
    }
}
