package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * 4.14b fork E: X22 the everything dashboard (the registry built from the app's own lists, every entry's fate, values and
 * their days, search, sections, pins and order) and X23 replay (minute arrays, hour steps, day totals). Made-up numbers only.
 */
class DashTest {
    private val reg = Dash.reg
    private val today = LocalDate.of(2026, 12, 6)
    private val zone = ZoneId.systemDefault()
    private fun ctx(s: UiState, day: LocalDate = today) = DashCtx(s, day, Sample.now.toEpochMilli(), zone, today)

    // ---- the registry

    @Test fun everyRegistryEntryHasATileOrANamedReason() {
        val series = reg.tiles.count { it.series != null }
        val own = reg.tiles.count { it.num != null }
        val more = DashNums.MORE.values.sumOf { it.size }
        println("X22 tiles: ${reg.tiles.size} ($series series and kept results, $own own numbers of which $more are a number's other kinds or records); entries sharing a tile: " +
            "${reg.cover.values.count { it is Cover.Same }}; features without a tile: ${reg.without.size}")
        for ((name, why) in reg.without) println("  without a tile: $name: $why")
        val names = reg.uncovered.map { "${reg.names[it] ?: it} ($it)" }
        assertTrue(
            "registry entries with neither a tile nor a reason (give each a value source, an alias or a reason in DashNums):\n" +
                names.joinToString("\n"),
            reg.uncovered.isEmpty(),
        )
        val entries = Dash.seriesDefs().map { "series:${it.key}" } + Explain.NUMS.map { "num:${it.id}" }
        assertEquals(entries.toSet(), reg.cover.keys + reg.uncovered)
    }

    @Test fun twoHundredPlusTilesEachOnce() {
        assertTrue("${reg.tiles.size} tiles", reg.tiles.size >= 200)
        assertEquals(reg.tiles.size, reg.tiles.map { it.id }.toSet().size)
        assertTrue(reg.tiles.all { it.name.isNotBlank() && it.open.isNotBlank() })
        // every tab has tiles, games under Games
        for (g in DashGroup.entries) assertTrue(g.word, reg.group(g).isNotEmpty())
        assertTrue(GameMetrics.all.all { reg.byId["s:${it.key}"]?.group == DashGroup.GAMES })
    }

    @Test fun theTablesNameRealNumbersAndAliasesPointAtTiles() {
        val ids = Explain.NUMS.map { it.id }.toSet()
        val stale = (DashNums.all.keys + DashNums.ALIAS.keys + DashNums.NONE.keys + DashNums.MORE.keys + DashNums.NAMES.keys) - ids
        assertEquals("value sources for numbers no longer in Explain.NUMS", emptySet<String>(), stale)
        for ((id, p) in DashNums.ALIAS) assertNotNull("$id -> ${p.first}", reg.byId[p.first])
        val twice = DashNums.all.keys.intersect(DashNums.ALIAS.keys) + DashNums.all.keys.intersect(DashNums.NONE.keys) +
            DashNums.ALIAS.keys.intersect(DashNums.NONE.keys)
        assertEquals(emptySet<String>(), twice)
        for ((id, l) in DashNums.MORE) for (m in l) assertTrue(m.id, m.id.startsWith("$id."))
        assertEquals(reg.tiles.count { it.num != null }, reg.srcOf.size)
        // an own-number tile carries the number's own source tag
        for (t in reg.tiles) t.num?.let { n -> assertEquals(t.id, Explain.NUMS.first { it.id == n }.src, t.src) }
    }

    @Test fun aNewNumberWithNoSourceIsNamed() {
        val extra = Num("madeUpNew", Src.WORKED, listOf("A made-up number, "), "Not a real number.", "Made up for a test.")
        val r = Dash.build(nums = Explain.NUMS + extra)
        assertEquals(listOf("num:madeUpNew"), r.uncovered)
        assertTrue(r.without.any { it.second == "no value source yet" })
        // an alias to a tile that does not exist is named too
        val r2 = Dash.build(alias = DashNums.ALIAS + ("madeUpNew" to ("s:noSuchTile" to "made up")), nums = Explain.NUMS + extra)
        assertEquals(listOf("num:madeUpNew"), r2.uncovered)
    }

    // ---- values

    @Test fun seriesTilesWriteTheirNumbersAsTheirOwnScreens() {
        for (d in Dash.seriesDefs()) for (v in listOf(0.0, 7.25, 58.0, 412.5)) {
            val (text, unit) = numText(d, v)
            assertEquals(d.key, text, Dash.fmt(Dash.fmtOf(d), v))
            assertEquals(d.key, if (Dash.of100(d)) "of 100" else unit, Dash.unitOf(d))
        }
    }

    @Test fun aTileSaysWhichDayItsValueIsFrom() {
        val rest = Metrics.byKey.getValue("rest")
        val v = Dash.seriesVal(rest, mapOf(today.minusDays(2) to 57.0, today.minusDays(3) to 58.0, today.plusDays(1) to 99.0), today)
        assertEquals("57", v.text)
        assertEquals(today.minusDays(2), v.day)
        assertEquals(Fmt.date(today.minusDays(2), today), v.note)
        assertEquals(Dash.SPARK_DAYS, v.spark!!.size)
        assertNull(v.spark!!.last())
        val y = Dash.seriesVal(rest, mapOf(today.minusDays(1) to 57.0), today)
        assertEquals("Yesterday", y.note)
        assertNull("one point draws no line", y.spark)
        assertEquals("Today", Dash.seriesVal(rest, mapOf(today to 56.0), today).note)
        assertEquals("Last night", Dash.seriesVal(Metrics.byKey.getValue("sleep"), mapOf(today to 7.5), today).note)
        assertTrue(Dash.seriesVal(rest, emptyMap(), today).empty)
        // a past day open: the newest value up to that day, worded against the real day
        val past = Dash.seriesVal(rest, mapOf(today.minusDays(3) to 58.0, today to 56.0), today.minusDays(3), real = today)
        assertEquals("58", past.text)
        assertEquals(Fmt.date(today.minusDays(3), today), past.note)
        assertEquals(0.8f, Dash.seriesVal(Metrics.byKey.getValue("readiness"), mapOf(today to 80.0), today).ring!!, 1e-6f)
    }

    @Test fun liveNumbersOnlyWhileLive() {
        val heart = DashNums.all.getValue("heartNow")
        val live = UiState(connected = true, bpm = 120, hrStaleS = 2)
        assertEquals("120", heart.get(ctx(live))!!.text)
        assertTrue("a stale reading is not shown as now", heart.get(ctx(live.copy(hrStaleS = 30)))!!.empty)
        assertTrue(heart.get(ctx(live.copy(connected = false)))!!.empty)
    }

    @Test fun everyValueSourceRunsOnAnEmptyAndASampleState() {
        for (s in listOf(UiState(), CS.ui)) {
            val c = DashCtx(s, Dash.today(s, sampleClock), Sample.now.toEpochMilli(), zone, today)
            for (src in DashNums.all.values + DashNums.MORE.values.flatten()) {
                val id = src.id
                val v = try { src.get(c) } catch (e: Exception) { throw AssertionError("$id threw ${e::class.simpleName}: ${e.message}", e) }
                if (v != null) assertTrue(id, v.empty || v.text.isNotBlank())
            }
        }
        val vals = Dash.numVals(reg, DashCtx(CS.ui, Dash.today(CS.ui, sampleClock), Sample.now.toEpochMilli(), zone, today))
        println("X22 own numbers with a value on the sample day: ${vals.values.count { !it.empty }} of ${vals.size}")
    }

    @Test fun onAPastDayOnlyThatDaysNumbersShow() {
        val past = Hist34.ui(viewDay = today.minusDays(3)).copy(setup = CS.ui.setup)
        assertTrue(past.past)
        val vals = Dash.numVals(reg, ctx(past, today.minusDays(3)))
        val shown = vals.filterValues { it.note != Dash.PAST_NOTE }.keys.map { it.removePrefix("n:") }.toSet()
        assertTrue(shown.all { it in DashNums.PAST_OK })
        assertEquals(Dash.PAST_NOTE, vals.getValue("n:heartNow").note)
    }

    @Test fun formatsCountUpToTheValueItself() {
        assertEquals("12,345", Dash.fmt(NumFmt.COUNT, 12345.0))
        assertEquals(Fmt.dur(95), Dash.fmt(NumFmt.DUR_MIN, 95.0))
        assertEquals("\u00B132\u00A0min", Dash.fmt(NumFmt.PM_MIN, 32.0))
        assertEquals(Fmt.change(-4.0, 0), Dash.fmt(NumFmt.SIGNED0, -4.0))
        assertEquals("1.25×", Dash.fmt(NumFmt.TIMES2, 1.25))
        val v = DashVal.of(61.0, NumFmt.COUNT, "bpm", "Today", today)
        assertEquals("61", v.text)
        assertTrue(DashVal.none("No reading").empty)
    }

    // ---- search, sections, pins, order

    @Test fun searchFindsByNameGroupSourceAndWords() {
        val all = reg.tiles
        assertEquals(all, Dash.search(all, "  "))
        val sleep = Dash.search(all, "SLEEP")
        assertTrue(sleep.isNotEmpty() && sleep.all { t -> (t.name + t.group.word + t.src.word + t.also).lowercase().contains("sleep") })
        val two = Dash.search(all, "resting heart")
        assertTrue(two.any { it.id == "s:rest" })
        assertTrue(Dash.search(all, "zzqx").isEmpty())
    }

    @Test fun sectionsPinsFirstThenEveryGroup() {
        val pins = listOf("s:steps", "s:rest")
        val all = Dash.sections(reg, pins, emptyList(), "", null)
        assertEquals("pinned", all.first().key)
        assertEquals("p:", all.first().prefix)
        assertEquals(pins, all.first().tiles.map { it.id })
        assertEquals(reg.tiles.size, all.drop(1).sumOf { it.tiles.size })
        val keys = all.flatMap { s -> s.tiles.map { s.prefix + it.id } }
        assertEquals("grid keys are unique", keys.size, keys.toSet().size)
        assertEquals(DashGroup.entries.map { it.name }, Dash.sections(reg, emptyList(), emptyList(), "", null).map { it.key })
        val heart = Dash.sections(reg, pins, emptyList(), "", "Heart").single()
        assertTrue(heart.tiles.all { it.group == DashGroup.HEART })
        assertEquals(pins, Dash.sections(reg, pins, emptyList(), "", Dash.PINNED).single().tiles.map { it.id })
        val found = Dash.sections(reg, pins, emptyList(), "steps", null).single()
        assertEquals("${found.tiles.size} found", found.title)
    }

    /** 4.15.1 (user ask, 13 Dec "Everything mostly empty"): band data but no test or game taken yet. */
    @Test fun emptyTilesFoldUnderTheirSection() {
        val s = CS.ui.copy(lab = LabUi())
        val day = Dash.today(s, sampleClock)
        val vals = Dash.seriesVals(s, day, zone, emptyMap()) + Dash.numVals(reg, DashCtx(s, day, Sample.now.toEpochMilli(), zone))
        val labKey = "s:" + Dash.seriesDefs().first { it.lab }.key
        val pins = listOf("s:steps", labKey)
        val secs = Dash.sections(reg, pins, emptyList(), "", null)
        var shown = 0
        for (sec in secs) {
            val f = Dash.fold(sec, vals)
            if (sec.key == Dash.PINNED) {
                assertEquals("pins stay whole, an empty one too", pins, f.shown.map { it.id })
                assertTrue(f.empty.isEmpty())
                continue
            }
            assertEquals("nothing lost or doubled", sec.tiles.map { it.id }.toSet(), (f.shown + f.empty).map { it.id }.toSet())
            assertEquals(sec.tiles.size, f.shown.size + f.empty.size)
            assertTrue(sec.key, f.shown.all { vals[it.id]?.empty == false })
            assertTrue(sec.key, f.empty.all { vals[it.id]?.empty != false })
            assertEquals("kept order", sec.tiles.filter { it in f.shown }, f.shown)
            shown += f.shown.size
        }
        assertTrue("every kept result folds when no test was taken", Dash.seriesDefs().filter { it.lab }.none { d -> secs.drop(1).any { sec -> Dash.fold(sec, vals).shown.any { it.id == "s:${d.key}" } } })
        val hits = Dash.sections(reg, pins, emptyList(), "balance", null).single()
        assertEquals("a search shows every hit", hits.tiles, Dash.fold(hits, vals).shown)
        val group = Dash.sections(reg, pins, emptyList(), "", "Activity").single()
        assertTrue(Dash.fold(group, vals).empty.isNotEmpty())
        println("4.15.1 board with band data and no tests: $shown of ${reg.tiles.size} tiles shown, ${reg.tiles.size - shown} folded; " +
            secs.drop(1).joinToString { sec -> Dash.fold(sec, vals).let { "${sec.title} ${it.shown.size}+${it.empty.size}" } })
    }

    /** 4.15.1 (user ask, 13 Dec "Nothing useful here show trends data"): no pins = the Today card shows trends. */
    @Test fun todayCardShowsTrendsWhenNothingIsPinned() {
        val s = CS.ui
        val vals = Dash.seriesVals(s, Dash.today(s, sampleClock), zone, emptyMap())
        val auto = Dash.todayAuto(vals)
        assertEquals(Dash.TODAY_AUTO, auto.size)
        assertEquals("s:steps", auto.first().id)
        assertTrue(auto.all { vals[it.id]?.empty == false && vals[it.id]?.spark != null })
        assertTrue("nothing synced: no tiles", Dash.todayAuto(emptyMap()).isEmpty())
        val two = mapOf(
            "s:rest" to DashVal.of(58.0, NumFmt.COUNT, "bpm", "Today"),
            "s:steps" to DashVal.of(5000.0, NumFmt.COUNT, "steps", "Today", spark = listOf(1.0, 2.0)),
            "s:sleep" to DashVal.none("Nothing kept yet"),
        )
        assertEquals("a line first, a value without one after, an empty one never", listOf("s:steps", "s:rest"), Dash.todayAuto(two).map { it.id })
    }

    @Test fun aFailedWorkOutIsNamedWithWhereItFailed() {
        val e = try { emptyList<Int>()[2]; null } catch (x: Exception) { x }!!
        val line = InsErr.of(e)
        assertTrue(line, line.startsWith("java.lang.IndexOutOfBoundsException"))
        assertTrue(line, line.contains("DashTest") && line.contains(" | "))
    }

    @Test fun layoutKeepsPinsAndOrder() {
        val text = DashLayout.text(listOf("s:steps", "n:heartNow"), listOf("s:rest", "s:hrv"))
        assertEquals(listOf("s:steps", "n:heartNow") to listOf("s:rest", "s:hrv"), DashLayout.parse(text))
        assertEquals(emptyList<String>() to emptyList<String>(), DashLayout.parse("garbage\n"))
        assertEquals(listOf("a", "b"), DashLayout.pin(listOf("a"), "b", true))
        assertEquals(listOf("a", "b"), DashLayout.pin(listOf("b", "a"), "b", true))
        assertEquals(listOf("a"), DashLayout.pin(listOf("a", "b"), "b", false))
        assertEquals(listOf("b", "a", "c"), DashLayout.move(listOf("a", "b", "c"), "b", -1))
        assertEquals(listOf("a", "b", "c"), DashLayout.move(listOf("a", "b", "c"), "a", -1))
        assertEquals(listOf("x", "b", "a", "c"), DashLayout.moveIn(listOf("x"), listOf("a", "b", "c"), "b", -1))
        val tiles = listOf("s:a", "s:b", "s:c").map { DashTile(it, it, DashGroup.HEART, Src.WORKED, TileLook.COUNT, "x") }
        assertEquals(listOf("s:c", "s:a", "s:b"), DashLayout.sort(tiles, listOf("s:c")).map { it.id })
    }

    @Test fun motionChoices() {
        assertEquals(DashMotion.FULL, DashMotion.of(null))
        assertEquals(DashMotion.CALM, DashMotion.of("calm"))
        val off = DashMotion.OFF
        assertEquals(0, off.countMs + off.drawMs + off.sweepMs + off.fadeMs)
        assertTrue(DashMotion.CALM.countMs <= DashMotion.FULL.countMs)
    }

    // ---- X23 replay

    /** A made-up day: worn 08:00-20:00 at 70 bpm with a 30-minute walk at 130 bpm from 12:00, 10 steps a minute. */
    private fun madeDay(): Minutes {
        val hr = IntArray(1440)
        val st = IntArray(1440)
        for (m in 8 * 60 until 20 * 60) { hr[m] = 70; st[m] = 10 }
        for (m in 12 * 60 until 12 * 60 + 30) { hr[m] = 130; st[m] = 100 }
        return Minutes(today.minusDays(1), hr, st)
    }

    @Test fun replayAddsUpTheMinutes() {
        val z = Zones(35, 58)
        val r = Replay.of(madeDay(), z)
        assertEquals(1440, r.size)
        assertEquals(0, r.steps[0])
        assertEquals(0, r.steps[8 * 60])
        assertEquals(690 * 10 + 30 * 100, r.steps[1440])
        assertEquals(12 * 60, r.worn[1440])
        assertEquals(70, r.hr[8 * 60 + 1])
        assertEquals(0, r.hr[1440])
        assertEquals(130, r.high[1440])
        assertEquals(70, r.high[12 * 60])
        fun inZone(b: Int) = if (z.zoneOf(b) >= 1) 1 else 0
        fun act(b: Int) = z.hrr(b).let { if (it >= 60) 2 else if (it >= 40) 1 else 0 }
        assertEquals(690 * inZone(70) + 30 * inZone(130), r.zoneMin[1440])
        assertEquals(690 * act(70) + 30 * act(130), r.active[1440])
        assertEquals(73, r.avg[1440])
        // no zones (age not set): no zone or active minutes, said so
        val n = Replay.of(madeDay(), null)
        assertFalse(n.zoned)
        assertEquals(0, n.zoneMin[1440] + n.active[1440])
    }

    @Test fun replayRunsTheDayInTwentySeconds() {
        assertEquals(0, Replay.minuteAt(0f, 1440, false))
        assertEquals(720, Replay.minuteAt(10f, 1440, false))
        assertEquals(1440, Replay.minuteAt(25f, 1440, false))
        assertEquals(1440 / 20f, Replay.perSecond(1440), 0f)
        // motion off: whole hours only
        assertEquals(10 * 60, Replay.minuteAt(8.5f, 1440, true))
        assertEquals(11 * 60, Replay.nextHour(10 * 60 + 5, 1440))
        assertEquals(1440, Replay.nextHour(23 * 60 + 59, 1440))
        assertEquals("24:00", Replay.clock(1440))
        assertEquals(Fmt.clock(14 * 60 + 32), Replay.clock(14 * 60 + 32))
    }

    @Test fun dayTotalsStayAtTheDayValue() {
        val d = Sample34.days.last { (it.wear ?: 0) > 0 && it.date.isBefore(Sample34.today) }.date
        val vals = Replay.dayVals(d, Sample34.days, emptyMap())
        assertEquals(Replay.DAY_KEYS.size, vals.size)
        assertTrue(vals.filter { !it.second.empty }.all { it.second.note == "whole day" && it.second.day == d })
        assertTrue(vals.first { it.first.key == "readiness" }.second.empty)
        val days = Replay.days(Sample34.days, Sample34.today)
        assertTrue(days.size in 1..14)
        assertEquals(days.sortedDescending(), days)
        assertFalse(days.any { it.isAfter(Sample34.today) })
    }

    // ---- M9 maths and words

    @Test fun frameBudgetMaths() {
        assertEquals(16.67f, DashBudget.budgetMs(60f), 0.01f)
        assertEquals(8.33f, DashBudget.budgetMs(120f), 0.01f)
        assertEquals(2, DashBudget.cols(393f - 32f, 156f, 12f))
        assertEquals(1, DashBudget.cols(393f - 32f, 312f, 12f))
        val n = DashBudget.visible(851f, 220f, 156f, 12f, 2)
        println("X22 tiles on a 393 x 851 dp screen under the header: $n")
        assertEquals(8, n)
    }

    @Test fun workingOutEveryTileIsCheap() {
        val s = CS.ui
        val day = Dash.today(s, sampleClock)
        Dash.seriesVals(s, day, zone, emptyMap())
        val t0 = System.nanoTime()
        repeat(5) { Dash.seriesVals(s, day, zone, emptyMap()) }
        val series = (System.nanoTime() - t0) / 5e6
        repeat(3) { Dash.numVals(reg, DashCtx(s, day, Sample.now.toEpochMilli(), zone)) }
        val t1 = System.nanoTime()
        repeat(20) { Dash.numVals(reg, DashCtx(s, day, Sample.now.toEpochMilli(), zone)) }
        val nums = (System.nanoTime() - t1) / 20e6
        // the slowest value sources (one context each, as on the phone)
        val each = reg.srcOf.entries.map { (id, src) ->
            val c = DashCtx(s, day, Sample.now.toEpochMilli(), zone)
            val t = System.nanoTime()
            repeat(5) { try { src.get(c) } catch (_: Exception) {} }
            id to (System.nanoTime() - t) / 5e6
        }.sortedByDescending { it.second }.take(5)
        println("X22 slowest own numbers: " + each.joinToString { "%s %.2f ms".format(it.first, it.second) })
        println("X22 timing on this PC (JVM): every series tile %.1f ms (worked out when the days change), every own number %.2f ms (each state change)".format(series, nums))
    }

    @Test fun wordsStayPlain() {
        val words = listOf(DashText.PRIVACY, DashText.HOW, DashText.FROM, DashText.REPLAY_HOW, DashText.REPLAY_FROM) +
            DashText.FEATURES.keys + DashText.FEATURES.values + DashText.NO_SUM.values +
            reg.tiles.map { it.name } + DashNums.NONE.values + DashNums.ALIAS.values.map { it.second }
        for (w in words) {
            assertFalse(w, w.contains('!'))
            assertFalse(w, Regex("\\b(level|points|XP)\\b", RegexOption.IGNORE_CASE).containsMatchIn(w))
        }
        assertTrue(DashText.PRIVACY.contains("filesDir/dash"))
        assertTrue(DashText.CARDS.keys == DashText.NO_SUM.keys)
    }
}
