package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.13 fork B, V9: the formula parser and evaluator on made-up values (no data of anyone). */
class FormulaTest {
    private fun ok(t: String): FParse.Ok = Formula.parse(t).let { assertTrue("$t: $it", it is FParse.Ok); it as FParse.Ok }
    private fun err(t: String): FParse.Err = Formula.parse(t).let { assertTrue("$t: $it", it is FParse.Err); it as FParse.Err }

    /** A formula's value with made-up numbers (steps 8,000, sleep 8 h, deep 90 min, the rest 1). */
    private val made = mapOf("steps" to 8000.0, "sleep" to 8.0, "deep" to 90.0, "rem" to 100.0, "active" to 30.0, "circuits" to 2.0, "rest" to 56.0, "hrv" to 40.0, "hrv7" to 42.0, "sleepScore" to 80.0, "vo2" to 45.0)
    private fun v(t: String, values: Map<String, Double> = made): Double? = Formula.eval(ok(t).expr) { values[it] }
    private fun close(want: Double, got: Double?) { assertTrue("$want vs $got", got != null && kotlin.math.abs(want - got) < 1e-9) }

    @Test fun multiplyingAndDividingGoFirst() {
        close(14.0, v("steps / steps + 3 x 4 + 1"))
        close(20.0, v("(steps / steps + 4) x 4"))
        close(3.0, v("10 - 4 - 3 + steps x 0"))
        close(2.0, v("100 / 10 / 5 + steps x 0"))
        close(1000.0, v("steps / sleep"))
    }

    @Test fun bracketsNestAndGroup() {
        close(1.0, v("((steps - 7000)) / 1000"))
        close(2.5, v("(deep + 10) / (sleep x 5)"))
        close(-80.0, v("-(deep - 10)"))
    }

    @Test fun xStarAndTimesAllMultiply() {
        for (t in listOf("active minutes x 2 + circuits", "active minutes * 2 + circuits", "active minutes × 2 + circuits", "active minutes X 2 + circuits")) close(62.0, v(t))
        close(6.0, v("2x3 + steps x 0"))
        close(16000.0, v("steps x2"))
        close(4000.0, v("steps ÷ 2"))
    }

    @Test fun aMinusBeforeANumberANameOrABracket() {
        close(-6.0, v("-2 x 3 + steps x 0"))
        close(-8000.0, v("-steps"))
        close(8005.0, v("steps - -5"))
        close(-5.0, v("- (2 + 3) + sleep x 0"))
        close(8000.0, v("--steps"))
    }

    @Test fun constantsMayGroupThousandsAndStartWithAPoint() {
        close(8.0, v("steps / 1,000"))
        close(4000.0, v("steps x .5"))
        close(0.25, v("1,000.5 x 0 + sleep / 32"))
    }

    @Test fun namesMatchLongestFirstAndTypedNamesFindTheirKey() {
        assertEquals(setOf("sleepScore", "sleep"), ok("sleep score / sleep").keys)
        assertEquals(setOf("deep", "rem"), ok("deep sleep + rem sleep").keys)
        assertEquals(setOf("hrv7", "hrv"), ok("hrv 7 nights - hrv").keys)
        assertEquals(setOf("sleep"), ok("Hours slept x 60").keys)
        assertEquals(setOf("rest"), ok("Resting   Heart Rate - 50").keys)
        assertEquals(setOf("vo2"), ok("vo2 max x 2").keys)
        assertEquals(setOf("steps", "sleep"), ok("steps/sleep").keys)
        assertEquals(setOf("active", "circuits"), ok("active minutes x 2 + circuits").keys)
        assertEquals(setOf("coffees", "lastBite", "screen", "bed", "wake"), ok("coffee + last bite to bed + screen time + bedtime - wake time").keys)
    }

    @Test fun theWrittenFormIsTheNamesAndOnlyTheBracketsNeeded() {
        assertEquals("steps / sleep", ok("Steps/Sleep").text)
        assertEquals("active minutes x 2 + circuits", ok("active  minutes*2+circuits").text)
        assertEquals("steps / (sleep x 60)", ok("steps / (sleep x 60)").text)
        assertEquals("(steps + deep sleep) x 2", ok("(steps + deep) x 2").text)
        assertEquals("steps + deep sleep + rem sleep", ok("steps + (deep + rem)").text)
        assertEquals("steps - (deep sleep - rem sleep)", ok("steps - (deep - rem)").text)
        assertEquals("-(steps + sleep)", ok("-(steps + sleep)").text)
        assertEquals("steps / 1000", ok("steps / 1,000").text)
        assertEquals("deep sleep x 0.5", ok("deep x .5").text)
        // the written form reads back to the same formula and the same value
        for (t in listOf("steps / (sleep x 60) - 3", "-(deep - rem) / 2", "steps - (deep - rem) x 2", "(steps + 1) / (sleep - 1) / 2", "2 x -steps")) {
            val a = ok(t)
            val b = ok(a.text)
            assertEquals(t, a.text, b.text)
            close(Formula.eval(a.expr) { made[it] }!!, Formula.eval(b.expr) { made[it] })
        }
    }

    @Test fun unknownNamesAreRefusedWithTheNameAndPlace() {
        val e = err("stesp / sleep")
        assertEquals(0, e.pos)
        assertEquals("stesp", e.name)
        assertEquals("Unknown name \"stesp\" at character 1", e.words)
        val e2 = err("steps / sleeep")
        assertEquals(8, e2.pos)
        assertEquals("sleeep", e2.name)
        assertEquals("xyz", err("steps x xyz").name)
        assertEquals("stepsx2", err("stepsx2").name)
        assertEquals("zone minutes", err("zone minutes x 2").name)
    }

    @Test fun errorsSayWhereTheProblemIs() {
        err("steps / / sleep").let { assertEquals(8, it.pos); assertEquals("A number or a name is missing before \"/\" at character 9", it.words) }
        err("steps /").let { assertTrue(it.atEnd); assertEquals("A number or a name is missing at the end", it.words) }
        err("(steps / sleep").let { assertEquals(0, it.pos); assertEquals("This bracket is never closed at character 1", it.words) }
        err("steps / sleep)").let { assertEquals(13, it.pos); assertEquals("This bracket closes nothing at character 14", it.words) }
        err("steps sleep").let { assertEquals(6, it.pos); assertEquals("An operator (+ - x /) is missing at character 7", it.words) }
        err("(steps sleep)").let { assertEquals(7, it.pos) }
        err("steps 2").let { assertEquals(6, it.pos) }
        err("steps + ()").let { assertEquals(9, it.pos); assertEquals("A number or a name is missing before this bracket at character 10", it.words) }
        err("steps ()").let { assertEquals(6, it.pos); assertEquals("An operator (+ - x /) is missing at character 7", it.words) }
        err("x steps").let { assertEquals(0, it.pos) }
        err("steps # 2").let { assertEquals(6, it.pos); assertTrue(it.words.startsWith("\"#\" is not a sign")) }
        err("steps / 1,5").let { assertEquals(9, it.pos) }
        assertEquals("Write a formula, for example steps / sleep", err("   ").words)
        assertEquals("Use at least one of your numbers, not only constants", err("2 + 3").words)
        assertEquals(Formula.MAX_LEN, err("steps + ".repeat(30)).pos)
        assertTrue(err("(".repeat(13) + "steps" + ")".repeat(13)).words.startsWith("Too many brackets"))
    }

    @Test fun aMissingInputOrADivisionByZeroGivesNoValue() {
        assertNull(v("steps / sleep", made - "sleep"))
        assertNull(v("steps x 0 + sleep", made - "steps"))
        assertNull(v("steps / 0"))
        assertNull(v("steps / (sleep - sleep)"))
        assertNull(v("steps / (sleep - 8)"))
        close(0.0, v("0 / steps"))
    }

    @Test fun everyNumberHasAWrittenName() {
        for (d in Metrics.all) assertEquals(d.key, Formula.LOOKUP[Formula.nameOf(d.key)])
        for (k in Views.EXTRAS + listOf("active", "circuits")) assertEquals(k, Formula.LOOKUP[Formula.nameOf(k)])
        assertEquals("hrv 7 nights", Formula.nameOf("hrv7"))
        assertEquals("calories burned", Formula.nameOf("kcal"))
        // a written name is never the start of a longer one with a sign in it, and holds no sign
        for (n in Formula.NAMES) assertTrue(n.name, n.name.none { it in "+-*/()×÷," })
    }
}
