package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * Air Live critic round 6, group 3 (air-dev's part): the section-1 "partly" rows of round-6-code.md. Each test failed on
 * cbb01cdb (the round-5 build) for the reason its id names.
 */
class R60_R6Group3Test {
    private fun src(name: String) = File("src/main/java/app/small/airlive/$name").readText()
    private val utc: ZoneId = ZoneOffset.UTC

    // ---------------------------------------------------------------- C-125: the five old-place lines, cravings, coins

    @Test fun c125TheFiveOldPlaceLinesNameRedlinePlaces() {
        assertFalse(src("ClearRecords.kt").contains("as on the Activity tab"))
        assertTrue(src("ClearRecords.kt").contains("as on MOVE > Active minutes"))
        assertFalse(src("ClearSettings.kt").contains("Heartbeat sound on Heart now"))
        assertTrue(src("ClearSettings.kt").contains("\"Heartbeat sound on Live heart\""))
        assertFalse(src("ClearSettings.kt").contains("Settings > Show"))
        assertFalse(src("ClearReading.kt").contains("Before and after (WEEK > Go to a day)")) // it is on Go to a day
        assertFalse(src("ClearOutSurf.kt").contains("Heart now")) // the floating heart opens Live heart
        // the weather switch is on Places tools, under WORKOUTS > Trails: every weather pointer says so
        for (f in listOf("ClearGauges.kt", "ClearTraining.kt", "ClearWays.kt")) {
            val bad = src(f).lines().filter { it.contains("weather") && it.contains("WORKOUTS > Trails") && !it.contains("WORKOUTS > Trails > Places tools") }
            assertTrue("$f: $bad", bad.isEmpty())
        }
        // the dashboard's arrange page names the Today card only in CLEAR (REDLINE has none)
        assertTrue(src("ClearDash.kt").contains("LookNow.look == AirLook.CLEAR) \"; the first"))
    }

    @Test fun c125NoCravingNowOnAPastDay() {
        val body = src("ClearFood.kt").substringAfter("fun CravingSection").substringBefore("\n}\n")
        val i = body.indexOf("TonalButton(\"Craving now\")")
        assertTrue(i > 0)
        assertTrue("the button sits under if (!s.past)", body.substring(0, i).contains("if (!s.past) {"))
    }

    @Test fun c125ACoinPlanStartedBeforeTheDeckCanFinish() {
        // 14-day coin plans started on 10 Dec 2026 (8 days lived on the coin before 18 Dec): on cbb01cdb 18 % of them could
        // never reach MIN_DAYS on one side; now the 6 days left are dealt to even the sides out
        val start = LocalDate.of(2026, 12, 10)
        var stuckBefore = 0
        for (id in 1L..2000L) {
            val e = Experiment(id, ExpHabit(HabitKind.WALK), ExpOutcome.HRV, ExpPlan(PlanKind.COIN, 14), start)
            val days = (0 until 14).map { start.plusDays(it.toLong()) }
            val test = days.count { ExpMath.arm(e, it) == Arm.TEST }
            assertTrue("id $id: $test test of 14", test >= ExpMath.MIN_DAYS && 14 - test >= ExpMath.MIN_DAYS)
            // the days lived before 18 Dec keep their coin
            for (d in days.filter { it.isBefore(ExpMath.BALANCED_FROM) }) assertEquals(ExpMath.coin(id, d), ExpMath.arm(e, d) == Arm.TEST)
            if (days.count { ExpMath.coin(id, it) }.let { it < ExpMath.MIN_DAYS || 14 - it < ExpMath.MIN_DAYS }) stuckBefore++
        }
        assertTrue("the old coin left some stuck: $stuckBefore", stuckBefore > 100)
    }

    // ---------------------------------------------------------------- C-117 the experiment card's day

    @Test fun c117TheExperimentCardsDayIsTheLivedDay() {
        val s = src("ClearExperiments.kt")
        assertFalse(s.contains("LocalDate.now("))
        assertTrue(s.contains("DayClock.today(LocalClock.current)"))
    }

    // ---------------------------------------------------------------- C-74 fitness age with an age but no zones

    @Test fun c74FitnessAgeNeedsOnlyTheAge() {
        val today = LocalDate.of(2026, 12, 6)
        val days = (0 until 10).map { DayRec(today.minusDays(it.toLong()), vo2 = 44.2, rest = 58.0) }
        val now = today.atTime(20, 0).atZone(utc).toInstant()
        val no = Insights.compute(InsIn(days, emptyMap(), now, utc, null, tags = emptyMap(), end = 0))
        val yes = Insights.compute(InsIn(days, emptyMap(), now, utc, null, tags = emptyMap(), end = 0, age = 40))
        assertEquals(null, no.fitness?.fitAge)
        assertEquals(Insights.fitness(days, today, 40)!!.fitAge, yes.fitness?.fitAge)
        assertNotNull(yes.fitness?.fitAge)
        // and the Fitness row gives a reason, never a bare dash
        assertFalse(src("ClearHeart.kt").contains("\"Needs your age\" else \"–\""))
    }

    // ---------------------------------------------------------------- C-90 the top tick's number at any density

    @Test fun c90TheTopNumberFitsAtEveryDensity() {
        var oldDrops = 0
        for (dpi in 120..640) {
            val dp = dpi / 160f
            for (sp in listOf(11f, 13f, 16f, 22f)) {
                val unitH = Math.round(sp * dp * 1.2f).toFloat()
                val labelH = Math.round(sp * dp * 1.2f).toFloat()
                // the plot top as ClearHeartPro reserves it, then y(180) through the same float sum
                val plotT = unitH + 6f * dp + labelH / 2f
                val plotB = plotT + 180f * dp
                val yLo = 40f; val yHi = 180f
                val yy = plotB - (180f - yLo) / (yHi - yLo) * (plotB - plotT)
                assertTrue("dpi $dpi sp $sp", ProGeo.tickFits(yy, labelH, unitH, dp))
                if (yy - labelH / 2f - 6f * dp - unitH < 0f) oldDrops++
            }
        }
        assertTrue("the old >= 0f rule dropped the top number somewhere: $oldDrops", oldDrops > 0)
    }

    // ---------------------------------------------------------------- C-53 (a) the ghost line's today

    @Test fun c53aTheGhostLineNeverShowsYesterdayAsToday() {
        val f = RedSample.full
        val today = DayClock.today(sampleClock)
        // the band's newest read is yesterday's (after midnight, before the first read of the new day), no merged day
        val stale = f.copy(history = f.history!!.copy(readAt = today.minusDays(1).atTime(21, 0).atZone(sampleClock.zone).toInstant()), heartToday = null)
        assertTrue(ghostHours(stale, today, 14).all { it == null })
        // with today's own minutes it draws
        assertTrue(ghostHours(f, today, 14).any { it != null })
        assertFalse(src("ClearLabSession.kt").contains("sbHourly(s.day?.hrMin"))
    }

    // ---------------------------------------------------------------- C-53 (b) a partial read

    @Test fun c53bAPartialSleepReadIsNamed() {
        val f = RedSample.full
        assertFalse(sleepUnread(f.copy(hcPartial = null)))
        assertTrue(sleepUnread(f.copy(hcPartial = HcPartial(setOf(Kind.SLEEP), null))))
        assertFalse(sleepUnread(f.copy(hcPartial = HcPartial(setOf(Kind.STEPS), null))))
    }

    // ---------------------------------------------------------------- C-114 one bedtime at 02:30 with a 04:00 day end

    @Test fun c114TonightAndTheBriefTakeOneDay() {
        val old = DayClock.endMin
        try {
            DayClock.endMin = 240
            val f = RedSample.full
            val st = f.copy(out = f.out.copy(eve = f.out.eve.copy(nextAlarm = null)))
            val zone = sampleClock.zone
            val now = DayClock.today(sampleClock).plusDays(1).atTime(2, 30).atZone(zone).toInstant().toEpochMilli()
            val day = DayClock.dayOfMs(now, zone)
            assertEquals(DayClock.today(sampleClock), day) // 02:30 is still the day before
            val plan = Brief.tonight(st, day, now, zone)
            val o = eveOpportunity(st, now, zone)
            if (plan != null || o != null) {
                assertNotNull(plan); assertNotNull(o)
                val wake = Instant.ofEpochMilli(o!!.wakeAt).atZone(zone).let { it.hour * 60 + it.minute }
                assertEquals(plan!!.wakeMin, wake)
            }
            assertFalse(src("Eve.kt").substringAfter("fun eveOpportunity").substringBefore("\n}\n").contains("toLocalDate()"))
            assertFalse(src("EveAndroid.kt").contains("LocalDate.now(zone)"))
        } finally { DayClock.endMin = old }
    }

    // ---------------------------------------------------------------- C-80 the edit note names the end that applied

    @Test fun c80AnEditNoteNamesOnlyTheEndThatApplied() {
        val d = LocalDate.of(2026, 12, 9)
        fun t(day: LocalDate, h: Int, m: Int) = day.atTime(h, m).atZone(utc).toInstant().toEpochMilli()
        val clock = { ms: Long -> Instant.ofEpochMilli(ms).atZone(utc).toLocalTime().toString() }
        // the edit: bed 22:30 (band 23:00), wake 07:30 (band 07:00); the night 6.0 joins now ends at 09:00, so only the bed applies
        val e = NightEdit(d, t(d.minusDays(1), 22, 30), t(d, 7, 30), t(d.minusDays(1), 23, 0), t(d, 7, 0), 0L)
        val joined = Sleep(Instant.ofEpochMilli(t(d.minusDays(1), 23, 0)), Instant.ofEpochMilli(t(d, 9, 0)), 540)
        val shown = NightEdits.apply(joined, e, null)
        assertTrue(shown.edited)
        assertEquals(true to false, NightEdits.ends(shown.sleep, e))
        val w = NightEdits.words(shown.sleep, e, clock)
        assertEquals("bed time edited by you; the band said 23:00", w)
        assertFalse(w.contains("07:30") || w.contains("07:00")) // no second wake time for the night
        // both ends applied: both named
        val same = Sleep(Instant.ofEpochMilli(t(d.minusDays(1), 23, 0)), Instant.ofEpochMilli(t(d, 7, 0)), 450)
        val both = NightEdits.apply(same, e, null).sleep
        assertEquals("times edited by you; the band said 23:00 to 07:00", NightEdits.words(both, e, clock))
        assertTrue(src("ClearEffort.kt").contains("NightEdits.ends(x.sleep, edit)"))
    }

    // ---------------------------------------------------------------- C-110 every renderer passes the app's sunlight

    @Test fun c110EveryAirThemeCallPassesSun() {
        val calls = File("src/main/java/app/small/airlive").listFiles()!!.filter { it.name.endsWith(".kt") }
            .flatMap { f -> f.readLines().withIndex().filter { (_, l) -> l.contains("AirTheme(") && !l.contains("fun AirTheme") }.map { f.name to it.value } }
        assertTrue(calls.size >= 5)
        for ((f, l) in calls) assertTrue("$f: $l", Regex("sun = |, sun, ").containsMatchIn(l))
    }

    // ---------------------------------------------------------------- C-102 one weight per day, typed ones too

    @Test fun c102ADaysWeightIsTheTypedWeighInEverywhere() {
        val d = LocalDate.of(2026, 12, 6)
        val w = listOf(Weigh(d, 70.4, false, 1L), Weigh(d, 69.8, true, 2L), Weigh(d.minusDays(1), 70.6, false, 3L))
        val by = BurnMath.dayWeighs(w)
        assertEquals(69.8, by.getValue(d).kg, 1e-9)
        assertEquals(70.6, by.getValue(d.minusDays(1)).kg, 1e-9)
        // the Weight page names each rate's window (28 days here, 14 on the Plateau check)
        assertTrue(src("ClearActivity.kt").contains("\"Rate, 28 days\""))
        assertFalse(src("Explain.kt").contains("(the plateau check's line)"))
    }
}
