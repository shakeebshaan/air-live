package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 4.13 fork B, V8 saved chart views and V9 own numbers: the numbers by day, the lists, the files. Made-up values only. */
class ViewsTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 20)

    private fun noon(d: LocalDate): Long = d.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun night(d: LocalDate, asleep: Int): Sleep {
        val end = d.atTime(7, 0).atZone(zone).toInstant()
        return Sleep(end.minusSeconds((asleep + 20) * 60L), end, asleep, deep = asleep / 6, light = asleep / 2, rem = asleep / 6, awake = 20)
    }

    /** [n] made-up days up to today: steps 5,000 + 100 a day, resting 60 - (days back % 3), 7 h asleep (no night 3 days back). */
    private fun days(n: Int): List<DayRec> = (n - 1 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        DayRec(d, steps = 5000 + 100 * (n - k), rest = 60.0 - k % 3, night = if (k == 3) null else night(d, 420))
    }

    private fun book(
        days: List<DayRec>, own: List<OwnNum> = emptyList(), scores: Map<LocalDate, Map<String, Double>> = emptyMap(),
        habits: List<Pair<Long, String>> = emptyList(), active: Map<LocalDate, Double> = emptyMap(), circuits: Map<LocalDate, Double> = emptyMap(),
    ) = Book(ViewIn(days, { Reading.table(ReadIn(days, habits, emptyList(), emptyMap(), zone, today, emptyMap())) }, scores, active, circuits, own, today))

    @Test fun theBookReadsEveryKindOfNumber() {
        val ds = days(10) + DayRec(today.plusDays(1), steps = 1, rest = 1.0)
        val scores = mapOf(
            today.minusDays(1) to mapOf("readiness" to 70.0), today to mapOf("readiness" to 75.0, "strain" to 9.0),
            today.plusDays(1) to mapOf("readiness" to 1.0),
        )
        val habits = listOf(noon(today.minusDays(2)) to "coffee", noon(today.minusDays(2)) + 3_600_000L to "coffee", noon(today) to "coffee")
        val b = book(ds, scores = scores, habits = habits, active = mapOf(today.minusDays(1) to 30.0, today to 10.0), circuits = mapOf(today.minusDays(2) to 1.0))
        val steps = b.series("steps")
        // today's steps are not over yet; a day after the day on show never counts
        assertEquals(9, steps.size)
        assertNull(steps[today])
        assertEquals(5900.0, steps[today.minusDays(1)]!!, 1e-9)
        // complete in the morning: today counts
        assertEquals(60.0, b.series("rest")[today]!!, 1e-9)
        assertEquals(10, b.series("rest").size)
        assertEquals(setOf(today.minusDays(1), today), b.series("readiness").keys)
        assertTrue(b.series("strain").isEmpty())
        // 3 days back has no night: no value, never zero
        assertEquals(9, b.series("sleep").size)
        assertEquals(7.0, b.series("sleep")[today]!!, 1e-9)
        // the day table: coffees only on a day with a tap, today's not over yet
        assertEquals(mapOf(today.minusDays(2) to 2.0), b.series("coffees"))
        assertEquals(mapOf(today.minusDays(1) to 30.0), b.series("active"))
        assertEquals(mapOf(today.minusDays(2) to 1.0), b.series("circuits"))
        assertTrue(b.series("weight").isEmpty())
        assertTrue(b.series("nothing").isEmpty())
    }

    @Test fun anOwnNumberHasAValueOnlyWhenEveryInputHasOne() {
        val ds = days(10).map { if (it.date == today.minusDays(5)) it.copy(night = night(it.date, 0)) else it }
        val o = OwnNum(1, "Steps an hour asleep", "steps / sleep", "steps an hour", null)
        val s = book(ds, own = listOf(o)).series(o.key)
        // today: steps not over yet; 3 days back: no night; 5 days back: 0 h asleep (a division by zero)
        assertEquals(7, s.size)
        assertFalse(today in s)
        assertFalse(today.minusDays(3) in s)
        assertFalse(today.minusDays(5) in s)
        assertEquals(5900.0 / 7.0, s[today.minusDays(1)]!!, 1e-9)
        // a formula that no longer reads has no values; one that uses an own number's name does not read
        assertTrue(book(ds, own = listOf(o.copy(formula = "steps / sleeep"))).series(o.key).isEmpty())
        assertTrue(Formula.parse("steps an hour asleep x 2") is FParse.Err)
        assertTrue(Views.usesActive(OwnNum(2, "Made-up", "active minutes x 2 + circuits", "", true)))
        assertFalse(Views.usesActive(o))
    }

    @Test fun anOwnNumbersHistoryAndUsualRange() {
        val o = OwnNum(2, "Made-up", "steps / 1000", "", true)
        // 40 days back has 40, yesterday has 1; today has none yet
        val values = (40 downTo 1).associate { k -> today.minusDays(k.toLong()) to k.toDouble() }
        val h = Views.history(o, values, today)!!
        assertEquals(today.minusDays(40), h.first)
        assertEquals(41, h.size)
        assertTrue(h.values.last().isNaN())
        assertEquals("own:2", h.def.key)
        assertEquals(true, h.def.up)
        assertEquals(0, h.def.dec)
        // the usual = the middle half of the 30 days before (History.kt's rule): 31 down to 2
        val i = h.indexOf(today.minusDays(1))
        val w = (2..31).map { it.toDouble() }
        assertEquals(Stats.pctl(w, 0.25) to Stats.pctl(w, 0.75), h.usual(i, emptySet()))
        // tagged days are left out of it
        val skip = (2..11).map { today.minusDays(it.toLong()) }.toSet()
        val w2 = (12..31).map { it.toDouble() }
        assertEquals(Stats.pctl(w2, 0.25) to Stats.pctl(w2, 0.75), h.usual(i, skip))
        assertNull(Views.history(o, emptyMap(), today))
    }

    @Test fun circuitsCountEachDayFromTheFirst() {
        fun at(d: LocalDate, h: Int) = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
        val m = Views.circuits(listOf(at(today.minusDays(5), 8), at(today.minusDays(5), 18), at(today.minusDays(3), 7), at(today, 9)), zone, today)
        assertEquals((5 downTo 1).map { today.minusDays(it.toLong()) }, m.keys.toList())
        assertEquals(2.0, m[today.minusDays(5)]!!, 0.0)
        assertEquals(0.0, m[today.minusDays(4)]!!, 0.0)
        assertEquals(1.0, m[today.minusDays(3)]!!, 0.0)
        assertNull(m[today])
        assertTrue(Views.circuits(emptyList(), zone, today).isEmpty())
    }

    @Test fun activeMinutesFollowTheActivityRule() {
        // made-up zones: max 180, reserve 120 (40 % = 108 bpm, 60 % = 132 bpm)
        val z = Zones(40, 60)
        val hr = IntArray(1440)
        for (i in 0 until 500) hr[i] = 70
        for (i in 500 until 520) hr[i] = 110
        for (i in 520 until 530) hr[i] = 140
        assertEquals(20 + 2 * 10, Views.activeMinutes(hr, z))
        // under 8 hours worn: unknown, not zero
        assertNull(Views.activeMinutes(IntArray(1440).also { for (i in 0 until 400) it[i] = 140 }, z))
    }

    @Test fun viewsKeepTheirOrderNamesKeysAndRange() {
        val v = listOf(SavedView(3, "Heart, sleep; and\nsteps", listOf("rest", "sleep", "steps"), 30), SavedView(1, "Two", listOf("own:2", "coffees"), 365))
        assertEquals(listOf(SavedView(3, "Heart sleep and steps", listOf("rest", "sleep", "steps"), 30), v[1]), ViewsStore.views(ViewsStore.viewsText(v)))
        // bad lines are skipped; an unknown range is 90 days; a fourth key is dropped; an id twice keeps the first
        val odd = ViewsStore.views("x,30,rest;sleep,Bad id\n4,45,rest;sleep;steps;hrv,Four\n5,90,,No keys\n4,30,rest;hrv,Same id\n")
        assertEquals(listOf(SavedView(4, "Four", listOf("rest", "sleep", "steps"), 90)), odd)
    }

    @Test fun ownNumbersRoundTrip() {
        val o = listOf(
            OwnNum(1, "Steps an hour asleep", "steps / sleep", "steps an hour", null),
            OwnNum(2, "Deep share", "deep sleep / (sleep x 60) x 100", "%", true),
            OwnNum(5, "Lower", "resting heart rate - 50", "", false),
        )
        assertEquals(o, ViewsStore.own(ViewsStore.ownText(o)))
        assertTrue(ViewsStore.own("1,higher,,unit,steps\nx,higher,Name,,steps\n2,lower,Name,,\n").isEmpty())
    }

    @Test fun listsPutMoveDeleteAndTheLimit() {
        val a = SavedView(1, "A", listOf("rest", "sleep"), 90)
        val b = SavedView(2, "B", listOf("steps", "hrv"), 30)
        var l = Views.putView(Views.putView(emptyList(), a), b)
        assertEquals(listOf(1, 2), l.map { it.id })
        l = Views.putView(l, a.copy(name = "A again", days = 365))
        assertEquals(listOf("A again", "B"), l.map { it.name })
        assertEquals(365, l[0].days)
        assertEquals(listOf(2, 1), Views.move(l, 2, -1) { it.id }.map { it.id })
        assertEquals(l, Views.move(l, 1, -1) { it.id })
        assertEquals(l, Views.move(l, 9, 1) { it.id })
        val full = (1..Views.MAX).fold(emptyList<SavedView>()) { acc, i -> Views.putView(acc, SavedView(i, "V$i", listOf("rest", "hrv"), 90)) }
        assertEquals(Views.MAX, full.size)
        assertEquals(full, Views.putView(full, SavedView(99, "One more", listOf("rest", "hrv"), 90)))
        Views.putView(emptyList(), SavedView(7, " ", listOf("rest", "hrv", "sleep", "steps"), 7)).single().let {
            assertEquals(3, it.keys.size)
            assertEquals("View 7", it.name)
            assertEquals(90, it.days)
        }
        // a deleted own number leaves every view; keys nobody knows are dropped on load
        val withOwn = listOf(SavedView(1, "A", listOf("rest", "own:3"), 90))
        assertEquals(listOf("rest"), Views.dropKey(withOwn, "own:3").single().keys)
        assertEquals(listOf("rest"), Views.tidy(withOwn, emptyList()).single().keys)
        assertEquals(listOf("rest", "own:3"), Views.tidy(withOwn, listOf(OwnNum(3, "Made-up", "steps", "", null))).single().keys)
        assertTrue(Views.tidy(listOf(SavedView(1, "A", listOf("nope"), 90)), emptyList()).isEmpty())
        // own numbers keep their written form; one that does not read is not kept
        Views.putOwn(emptyList(), OwnNum(1, "", "Steps/Sleep", "steps, an hour", null)).single().let {
            assertEquals("steps / sleep", it.formula)
            assertEquals("Steps / sleep", it.name)
            assertEquals("steps an hour", it.unit)
        }
        assertTrue(Views.putOwn(emptyList(), OwnNum(1, "Bad", "steps / sleeep", "", null)).isEmpty())
        val fullOwn = (1..Views.MAX).map { OwnNum(it, "N$it", "steps", "", null) }
        assertEquals(fullOwn, Views.putOwn(fullOwn, OwnNum(99, "More", "sleep", "", null)))
        assertEquals(4, Views.nextId(listOf(1, 3, 2)))
        assertEquals(1, Views.nextId(emptyList()))
    }

    @Test fun aSharedFileCarriesTheFormulaAndNoValues() {
        val o = OwnNum(4, "Steps an hour asleep", "steps / sleep", "steps an hour", true)
        val text = ViewsStore.fileText(o)
        assertEquals("Air Live own number v1\nname: Steps an hour asleep\nformula: steps / sleep\nunit: steps an hour\nbetter: higher\n", text)
        assertEquals("steps-an-hour-asleep.airnum", ViewsStore.fileName(o))
        val r = ViewsStore.fromFile(text, emptyList(), 1) as ViewsStore.Read.Ok
        assertEquals(o.copy(id = 1), r.o)
        assertFalse(r.renamed)
        // a name kept already with another formula: added under a new name
        val r2 = ViewsStore.fromFile(text, listOf(OwnNum(1, "Steps an hour asleep", "steps / deep sleep", "", null)), 2) as ViewsStore.Read.Ok
        assertEquals("Steps an hour asleep (2)", r2.o.name)
        assertTrue(r2.renamed)
        // typed by hand: a byte order mark, Windows line ends, a capital, an extra line, no unit, no better way
        val loose = "\uFEFFAir Live own number v1\r\nName:  Hours awake \r\nformula: 24 - Hours slept\r\nnote: ignored\r\n"
        (ViewsStore.fromFile(loose, emptyList(), 3) as ViewsStore.Read.Ok).o.let {
            assertEquals("24 - sleep", it.formula)
            assertEquals("Hours awake", it.name)
            assertEquals("", it.unit)
            assertNull(it.up)
        }
    }

    @Test fun aSharedFileIsRefusedWithItsReason() {
        fun no(t: String, own: List<OwnNum> = emptyList()) = (ViewsStore.fromFile(t, own, 9) as ViewsStore.Read.No).why
        assertTrue(no("Some other file\nname: A\nformula: steps\n").contains("not an Air Live own number"))
        assertTrue(no("").contains("not an Air Live own number"))
        assertTrue(no("Air Live own number v2\nname: A\nformula: steps\n").contains("newer Air Live (v2)"))
        assertEquals("Not added: the formula uses \"zone minutes\", a name this Air Live does not know.", no("Air Live own number v1\nname: A\nformula: zone minutes x 2\n"))
        assertTrue(no("Air Live own number v1\nname: A\nformula: steps / / 2\n").startsWith("Not added: the formula does not read (a number or a name is missing"))
        assertEquals("Not added: the file has no formula.", no("Air Live own number v1\nname: A\n"))
        assertEquals("Not added: the file has no name.", no("Air Live own number v1\nformula: steps\n"))
        assertEquals("Not added: the file is larger than an own number can be.", no("Air Live own number v1\nname: A\nformula: steps\n" + "x".repeat(5000)))
        assertEquals("Already kept: a.", no("Air Live own number v1\nname: a\nformula: Steps\n", listOf(OwnNum(1, "A", "steps", "", null))))
        val full = (1..Views.MAX).map { OwnNum(it, "N$it", "steps", "", null) }
        assertTrue(no("Air Live own number v1\nname: New\nformula: sleep\n", full).contains("${Views.MAX} own numbers"))
    }

    @Test fun valuesInTheirOwnWords() {
        assertEquals(0, Views.dec(listOf(1150.0, 980.0)))
        assertEquals(1, Views.dec(listOf(12.5)))
        assertEquals(2, Views.dec(listOf(0.42)))
        assertEquals(1, Views.dec(emptyList()))
        // counts (active minutes x 2 + circuits) stay whole
        assertEquals(0, Views.dec(listOf(68.0, 12.0, 3.0)))
        val own = listOf(OwnNum(1, "Made-up", "steps / sleep", "steps an hour", null), OwnNum(2, "Bare", "steps", "", null))
        assertEquals("1,150 steps an hour", Views.fmt("own:1", 1150.0, own, 0))
        assertEquals("0.42", Views.fmt("own:2", 0.42, own, 2))
        assertEquals("8,200 steps", Views.fmt("steps", 8200.0, own))
        assertEquals(ReadNums.fmt("bed", 690.0), Views.fmt("bed", 690.0, own))
        assertEquals("2 circuits", Views.fmt("circuits", 2.0, own))
        assertEquals("1 circuit", Views.fmt("circuits", 1.0, own))
        assertEquals(Fmt.dur(45), Views.fmt("active", 45.0, own))
        assertEquals(numLine(Metrics.byKey.getValue("rest"), 56.0), Views.fmt("rest", 56.0, own))
    }

    @Test fun aViewsLinesEachOnTheirOwnScale() {
        val b = book(days(10))
        val dates = Views.dates(today, 30)
        assertEquals(30, dates.size)
        assertEquals(today, dates.last())
        assertEquals(today.minusDays(29), dates.first())
        val rest = Views.line(b, "rest", dates)
        assertEquals(10, rest.n)
        assertEquals(58.0, rest.lo!!, 1e-9)
        assertEquals(60.0, rest.hi!!, 1e-9)
        // before the first kept day: a gap, never zero
        assertNull(rest.values.first())
        assertEquals(0.0, Views.frac(58.0, 58.0, 60.0), 1e-9)
        assertEquals(1.0, Views.frac(60.0, 58.0, 60.0), 1e-9)
        assertEquals(0.5, Views.frac(7.0, 7.0, 7.0), 1e-9)
        // what a view can pick: the 25 and 4.7's 6 extras, then own numbers; active minutes and circuits in formulas only
        assertEquals(31, Views.pickable(emptyList()).size)
        assertEquals("own:4", Views.pickable(listOf(OwnNum(4, "Mine", "steps", "", null))).last().key)
        assertNull(Views.pickable(emptyList()).firstOrNull { it.key == "active" })
        assertEquals("Active minutes", Views.of("active", emptyList())?.name)
        assertTrue(ViewsText.PRIVACY.contains("private storage") && !ViewsText.PRIVACY.contains('!'))
    }
}
