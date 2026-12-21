package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Critic round 5, group 4: the minors (C-121 to C-125, P-83 to P-92, C-76, C-100, C-62), one test or more each. Made-up values only. */
class R60_R5Group4Test {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 11) // a Friday
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = at(day, h, m).toEpochMilli()
    private fun src(name: String): String = File("src/main/java/app/small/airlive/$name").readText()

    // ---------------------------------------------------------------- P-87: one duration format on tabs and pages

    @Test fun p87TabsAndPagesWriteDurationsOneWay() {
        assertEquals("6\u00A0h\u00A030\u00A0m", rlDur(390))
        assertEquals(Fmt.dur(1057), rlDur(1057))
        assertEquals("8\u00A0h", durHm(480))
        assertEquals("45\u00A0min", rlDur(45))
    }

    // ---------------------------------------------------------------- P-85 / C-122: the 7 mornings in words

    @Test fun p85RestingMorningsUnderTheUsualAreBetter() {
        assertEquals("4 better than your usual, 1 in it, 2 above", RestWeek.words(4, 1, 2))
        assertEquals("3 in your usual, 4 above", RestWeek.words(0, 3, 4))
        assertEquals("7 above your usual", RestWeek.words(0, 0, 7))
    }

    // ---------------------------------------------------------------- C-123: numbers on MOVE

    @Test fun c123ABoardLabelNeverRoundsUpToTheNextThousand() {
        assertEquals("9.9k", rlShort(9_951))
        assertEquals("9.9k", rlShort(9_999))
        assertEquals("10.0k", rlShort(10_049))
        assertEquals("950", rlShort(950))
    }

    @Test fun c123HoursMovedAfterALateWakeSaysZeroNotZeroOfZero() {
        assertEquals("0", HoursMoved.Now(0, 0, 9, 13 * 60, 22 * 60, emptySet()).count())
        assertEquals("3 of 5", HoursMoved.Now(3, 5, 4, 7 * 60, 22 * 60, emptySet()).count())
    }

    // ---------------------------------------------------------------- P-88: the waking hours follow the quiet time

    @Test fun p88WakingHoursEndWhereTheQuietTimeStarts() {
        val c = StillCfg() // quiet 22:30 to 07:00
        assertEquals(7, StillCfg.wakeFromH(c))
        assertEquals(23, StillCfg.wakeToH(c)) // 22:00-23:00 counts: 22:00 to 22:30 is waking time
        val even = StillCfg(offFrom = 22 * 60, offTo = 6 * 60)
        assertEquals(6, StillCfg.wakeFromH(even))
        assertEquals(22, StillCfg.wakeToH(even))
    }

    @Test fun p88TheHoursMovedWindowEndsAtTheQuietTime() {
        val tiles = (7..22).map { HourTile(it, if (it < 12) 400 else 0, false) }
        val n = HoursMoved.of(tiles, 20 * 60, cfg = StillCfg())!!
        assertEquals(22 * 60 + 30, n.toMin)
        assertTrue(n.window(), n.window().startsWith("of 07:00 to 22:30"))
        // a quiet time on the hour, or none handed in: the last hour's end
        assertEquals(22 * 60, HoursMoved.of(tiles.dropLast(1), 20 * 60, cfg = StillCfg(offFrom = 22 * 60, offTo = 6 * 60))!!.toMin)
        assertEquals(23 * 60, HoursMoved.of(tiles, 20 * 60)!!.toMin)
        // every caller hands in the quiet time
        assertFalse(src("RedlineToday.kt").contains("sleepsOf(s, lived, clock.zone)))?.let"))
        assertEquals(2, Regex("""HoursMoved\.of\([^\n]*, c\)""").findAll(src("ClearActivity.kt")).count())
    }

    // ---------------------------------------------------------------- section 4: auto-lite is motion off

    @Test fun r5AutoLiteHoldsEveryRedlineMotionStill() {
        val k = src("RedlineKit.kt")
        assertTrue(k.contains("val still = LocalStill.current || LocalPulseAt.current != null || Lite.on")) // slam-in
        assertTrue(k.contains("val still = LocalStill.current || Lite.on")) // numeral roll
        assertEquals(2, Regex("""fx != null \|\| Lite\.on""").findAll(k).count()) // bar fill, lap board grow
        assertTrue(src("RedlineToday.kt").contains("LocalFxAt.current != null || Lite.on")) // flag wave
    }

    // ---------------------------------------------------------------- C-121: sleep

    @Test fun c121AnAfternoonNapAfterALateWakeStaysANap() {
        val night = Sleep(at(d.minusDays(1), 23, 30), at(d, 13, 30), 720)
        val nap = Sleep(at(d, 14), at(d, 15, 30), 80)
        assertEquals(2, DayMath.join(listOf(night, nap), zone).size)
        // a morning piece 30 minutes after the wake is still the night
        val early = Sleep(at(d.minusDays(1), 23), at(d, 9), 450)
        val morning = Sleep(at(d, 9, 30), at(d, 11), 80)
        assertEquals(1, DayMath.join(listOf(early, morning), zone).size)
    }

    @Test fun c121ADaytimeMainSleepIsNamedByItsDay() {
        assertEquals("${Fmt.weekday(d)} 08:00 to 15:00", slSpan(Sleep(at(d, 8), at(d, 15), 400), zone))
        assertEquals("${Fmt.weekday(d.minusDays(1))} night 04:00 to ${Fmt.weekday(d)} 11:00", slSpan(Sleep(at(d, 4), at(d, 11), 400), zone))
    }

    @Test fun c121TheBedroomChartIsOneNight() {
        val h = 3_600_000L
        val t0 = ms(d.minusDays(1), 1)
        val last = (0 until 6).map { BedLog(t0 + 20 * h + it * 600_000L, 0.5f, 35f) }
        val older = (0 until 6).map { BedLog(t0 + it * 600_000L, 0.5f, 35f) }
        assertEquals(last, PhoneMath.lastRun(older + last))
        assertEquals(last, PhoneMath.lastRun(last))
    }

    @Test fun c121AShortNightNotSettledYetIsHeldNotMissing() {
        val band = "com.google.android.apps.fitbit"
        val rows = listOf(HcRow(Kind.SLEEP, band, at(d, 0, 30), at(d, 2), 85.0))
        val b = BandHistory.summarize(rows, at(d, 0), at(d, 3), zone = zone)
        assertNull(b.sleepMin)
        assertTrue(b.sleepHeld)
        assertEquals("Last night: a short sleep so far", LastNight.HELD)
        // a nap is never held as a night
        val nap = BandHistory.summarize(listOf(HcRow(Kind.SLEEP, band, at(d, 14), at(d, 15), 55.0)), at(d, 0), at(d, 16), zone = zone)
        assertFalse(nap.sleepHeld)
    }

    // ---------------------------------------------------------------- P-84: a past day says "that day"

    @Test fun p84RecoveryOnAPastDaySaysThatDay() {
        val r = HeartFacts.Recovery(HeartFacts.Drop(at(d, 18), 19, "Run"), 22, 3, emptyList())
        assertTrue(HeartFacts.recoveryWords(r, d, zone, past = true).contains("· that day"))
        assertTrue(HeartFacts.recoveryWords(r, d, zone).contains("· today"))
    }

    // ---------------------------------------------------------------- C-124: 5.x services (source order where Android runs it)

    @Test fun c124TheTrailIsAskedForBeforeTheRecordServiceStops() {
        val e = src("Engine.kt")
        val ask = e.indexOf("try { Trails.afterRecording(app) }")
        val stop = e.indexOf("if (!Lab.keepAlive && !Out.keepAlive) RecordService.stop(app)")
        assertTrue("$ask < $stop", ask in 0 until stop)
        // the trail yields to the recording itself, never to the record service being up for the floating heart
        assertFalse(src("Trails.kt").contains("if (RecordService.up || Engine.peek()?.ui?.recording == true)"))
        // a read that comes while the archive job runs is kept for right after
        assertTrue(e.contains("if (archiveJob?.isActive == true) { archiveNext = day; return }"))
    }

    @Test fun c124AWalkInsideTheLastFlushCallsTheStillStopOff() {
        val t = src("Trails.kt")
        assertTrue(t.contains("if (started && finishing && stillStop)"))
        assertTrue(t.contains("if (requestCode == FLUSH_END) { main.removeCallbacks(endNow); if (finishing) endNow.run() }"))
    }

    @Test fun c124TheNightNotificationOpensOverSleep() {
        assertTrue(src("OutPing.kt").contains("PingActions.NIGHT -> 3 to \"night\""))
    }

    // ---------------------------------------------------------------- C-125: experiments always finish

    @Test fun c125ANewCoinFlipExperimentHasHalfItsDaysOnEachSide() {
        for (id in 1L..300L) for (n in listOf(14, 21, 28)) {
            val e = Experiment(id, ExpHabit(HabitKind.NO_ALCOHOL), ExpOutcome.HRV, ExpPlan(PlanKind.COIN, n), LocalDate.of(2026, 12, 20))
            val test = (0 until n).count { ExpMath.arm(e, e.start.plusDays(it.toLong())) == Arm.TEST }
            assertEquals("id $id n $n", n / 2, test)
        }
        // one started before the change keeps its coin: no day already lived changes side
        val old = Experiment(7L, ExpHabit(HabitKind.NO_ALCOHOL), ExpOutcome.HRV, ExpPlan(PlanKind.COIN, 14), LocalDate.of(2026, 12, 1))
        for (i in 0 until 14) {
            val day = old.start.plusDays(i.toLong())
            assertEquals(if (ExpMath.coin(7L, day)) Arm.TEST else Arm.NORMAL, ExpMath.arm(old, day))
        }
    }

    @Test fun c125PinnedCardsLeadTheToolsSlot() {
        val all = listOf("sharing", "closegap", "spikes", "sleepop", "steps")
        val ids = MomentSlot.ids(all, listOf("sleepop"), emptyList(), emptySet(), false, emptyList())
        assertEquals(listOf("sharing", "sleepop"), ids.take(2))
    }

    @Test fun c125NoScreenWordPointsAtAnOldClearPlace() {
        // CLEAR's tabs (Today, Activity, Trends, Heart, Sleep) and its "Today's trail and places" / "Today's Quick log" cards
        // are not on screen in REDLINE: every line that sends them somewhere names a REDLINE place (MOVE, HEART, WORKOUTS,
        // SLEEP, WEEK, Tools). The CLEAR card's own title "Today's trail and places" (and Explain's key for it) stays.
        // round 6 C-150: also "on Today", "the Activity tab", "Heart now" as a place, "Settings > Show" and the Today card
        val old = Regex("\"[^\"]*(Today's trail($|[^ ]| [^a])|Today's Quick log|(Today|Activity|Trends|Heart|Sleep) > |on Today\\b|Activity tab|(on|for|open) Heart now|Settings > Show|on the Today card)")
        val comment = Regex("""^\s*(//|\*|/\*)""")
        val hits = File("src/main/java/app/small/airlive").listFiles()!!.filter { it.name.endsWith(".kt") && !it.name.startsWith("Lang") }
            .flatMap { f ->
                val ls = f.readLines()
                // a line drawn only in CLEAR (its look named on the line, or the else of a REDLINE branch just above) keeps CLEAR's place names
                fun clearOnly(i: Int) = ls[i].contains("AirLook.CLEAR") || ls[i].contains("LookNow.redline) ") ||
                    (ls[i].trimStart().startsWith("else ") && i > 0 && ls[i - 1].contains("if (LookNow.redline)"))
                ls.withIndex().filter { (i, l) -> !comment.containsMatchIn(l) && old.containsMatchIn(l) && !clearOnly(i) }.map { "${f.name}:${it.index + 1}" }
            }
        assertTrue(hits.joinToString("\n"), hits.isEmpty())
        // the language tables follow the screen words (LangTest checks each key is real text)
        for (t in listOf("LangHi.kt", "LangTe.kt", "LangUr.kt")) assertFalse(t, src(t).contains("Switch it on in Today's trail and places."))
    }

    @Test fun c125TheQuickLogHasAPlaceInTools() {
        // since P-51 nothing in REDLINE opens the 5.x card list, so Tools draws the Quick log itself (today only)
        val tools = src("RedlinePage.kt").substringAfter("fun RlToolsScreen").substringBefore("RlDayStrip(s)")
        assertTrue(tools.contains("if (!s.past)") && tools.contains("TodayCard(\"quicklog\", s)"))
        assertTrue("quicklog" in MomentSlot.DAILY) // so the NOW slot never draws it a second time
        assertTrue(src("ClearFood.kt").contains("log each dose from Tools > Quick log."))
    }

    // ---------------------------------------------------------------- P-89: the sample tells one story

    @Test fun p89TheSampleDayTellsOneStory() {
        val t = Sample31.today
        val z = Sample34.zone
        // (1) sitting since 18:58: no band steps from then, no phone steps since the sync, the newest mark is that still
        val st = Sample31.mins.getValue(t).steps
        assertTrue((18 * 60 + 58 until st.size).all { st[it] == 0 })
        assertTrue((18 * 60 + 44 until 18 * 60 + 58).all { st[it] > 0 })
        assertEquals(0L, CS.ui.phoneGap?.steps)
        val last = CS.ui.marks.maxBy { it.t }
        assertEquals(Doing.STILL, last.what)
        assertEquals(Sample.now.minusSeconds(Sample60.STILL_MIN * 60L).toEpochMilli(), last.t)
        // (2) every recovery test and every trail run is in the band's minutes of its day
        for (r in Sample3.recoveries) {
            val day = Instant.ofEpochSecond(r.at).atZone(z).toLocalDate()
            val hr = Sample31.mins.getValue(day).hr
            assertTrue("$day ${hr[19 * 60 + 29]} vs ${r.peak}", hr[19 * 60 + 29] >= r.peak - 3)
        }
        var runs = 0
        for (k in 1..13) {
            val day = t.minusDays(k.toLong())
            val secs = Sample31.trailRunSecs(day) ?: continue
            runs++
            assertTrue(Sample31.mins.getValue(day).hr[18 * 60 + 50 + secs / 120] > 120)
        }
        assertTrue(runs > 0)
        // (3) the 30 days' calories out are the day records' (Energy = Week against week)
        val out = Sample31.trends.getValue(Kind.TOTAL_KCAL)
        assertTrue(out.size >= 28)
        for (pt in out) assertEquals(Sample31.days.first { it.date == pt.date }.kcal!!, pt.value, 0.01)
    }

    // ---------------------------------------------------------------- P-92: as if flat on moving time

    @Test fun p92AsIfFlatOnFlatGroundIsTheMovingPace() {
        // 1 km east at 4 m/s (a fix a second), a 5-minute stop standing still halfway, flat all the way
        val pts = ArrayList<Pt>()
        var t = ms(d, 7)
        val metresPerDegree = 111_320.0
        for (m in 0..500 step 4) { pts += Pt(t, 0.0, m / metresPerDegree, 3f, 10.0); t += 1_000 }
        t += 300_000
        for (m in 504..1000 step 4) { pts += Pt(t, 0.0, m / metresPerDegree, 3f, 10.0); t += 1_000 }
        val st = TrackMath.stats(pts, emptyList())
        val moving = st.movingS * 1000.0 / st.distanceM
        val flat = Height.flatPace(pts)!!
        assertTrue("flat $flat moving $moving", kotlin.math.abs(flat - moving) < 10)
    }
}
