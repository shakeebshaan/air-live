package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

/*
 * Critic loop round 1 (12 Dec 2026): one test per logic fix, named after the finding id (C-n code lens, P-n product).
 * The C-2 test is CatchTest.stepsRaceCountsBandOnly.
 */
class Round1FixTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------ C-1 / C-11 the record service

    @Test fun c1_theServiceAlwaysHasAForegroundType() {
        for (sdk in listOf(26, 30, 31, 33, 34, 35, 36)) for (bt in listOf(false, true)) for (loc in listOf(false, true)) {
            val t = RecordPlan.types(sdk, bt, loc)
            assertTrue("sdk $sdk bt $bt loc $loc", t != 0)
        }
        assertEquals(RecordPlan.CONNECTED_DEVICE, RecordPlan.types(34, btConnect = false, location = false))
    }

    @Test fun c11_theCpuLockIsOnlyForOneSecondRowsAndRenews() {
        assertTrue(RecordPlan.needsCpu(recording = true, labTest = false, bedMotion = false))
        assertTrue(RecordPlan.needsCpu(recording = false, labTest = true, bedMotion = false))
        assertTrue(RecordPlan.needsCpu(recording = false, labTest = false, bedMotion = true))
        // Stand-ups, the lights, the TV page, sleep sounds: the service runs but the CPU may sleep
        assertFalse(RecordPlan.needsCpu(recording = false, labTest = false, bedMotion = false))
        assertTrue(RecordPlan.LOCK_RENEW_MS < RecordPlan.LOCK_MS)
        assertEquals(10 * 60_000L, RecordPlan.LOCK_MS)
    }

    // ------------------------------------------------------------ C-3 the automatic recovery test

    /** A brisk walk around 130 with ordinary wobble: one 3-second dip to 124 must not log a recovery. */
    @Test fun c3_aDipInASteadyEffortIsNoRecovery() {
        val d = RecoveryDetector(effortMin = 120)
        var sec = 0L
        val out = ArrayList<RecoveryResult>()
        repeat(150) { i -> d.feed(sec++, 128 + (i % 5))?.let { out += it } } // 128-132 for 2.5 minutes
        assertEquals(RecoveryDetector.Phase.EFFORT, d.phase)
        repeat(3) { d.feed(sec++, 124)?.let { out += it } } // 6 under the 20 s top of 130-132: starts a measure
        repeat(200) { i -> d.feed(sec++, 125 + (i % 7))?.let { out += it } } // keeps going at 125-131
        assertTrue("logged $out", out.isEmpty())
        assertTrue(d.phase != RecoveryDetector.Phase.MEASURE || d.t0 > sec - 31)
    }

    /** A real end (the heart falls well under the peak within 30 s and stays down) is still measured. */
    @Test fun c3_aRealFallIsStillMeasured() {
        val d = RecoveryDetector(effortMin = 140)
        var sec = 0L
        var r: RecoveryResult? = null
        repeat(150) { d.feed(sec++, 160) }
        repeat(200) { i -> d.feed(sec++, (118 + 42 * kotlin.math.exp(-i / 40.0)).toInt())?.let { r = it } }
        assertTrue(r != null && r!!.auto && r!!.drop60 > 20)
    }

    /** A slow cool-down that never drops 6 in 20 s ends EFFORT after 3 minutes; a later small spike starts nothing. */
    @Test fun c3_effortTimesOutAfterASlowCoolDown() {
        val d = RecoveryDetector(effortMin = 120)
        var sec = 0L
        val out = ArrayList<RecoveryResult>()
        repeat(150) { d.feed(sec++, 130) }
        assertEquals(RecoveryDetector.Phase.EFFORT, d.phase)
        // 130 down to 100 at 1 bpm every 5 s (4 in 20 s: never an end), then sitting at 100 for 4 minutes
        for (b in 129 downTo 100) repeat(5) { d.feed(sec++, b)?.let { out += it } }
        repeat(240) { d.feed(sec++, 100)?.let { out += it } }
        assertEquals(RecoveryDetector.Phase.WATCH, d.phase)
        // a small spike while sitting, then back down: no automatic test
        repeat(10) { d.feed(sec++, 112)?.let { out += it } }
        repeat(150) { d.feed(sec++, 98)?.let { out += it } }
        assertTrue(out.isEmpty())
        assertEquals(RecoveryDetector.Phase.WATCH, d.phase)
    }

    // ------------------------------------------------------------ C-4 metres per beat

    private val mDeg = 111_195.0

    private fun run(secs: Int, v: Double, bpmAt: (Int) -> Int?): List<Pt> =
        List(secs) { i -> Pt(1_000_000L + i * 1000L, 47.0 + i * v / mDeg, 8.0, 5f, null, v.toFloat(), bpmAt(i)) }

    @Test fun c4_aBandDropOutDoesNotInflateMetresPerBeat() {
        // 30 minutes at 2.5 m/s and 150 bpm, the band silent for 1 minute (97 % covered)
        val short = TrackMath.stats(run(1800, 2.5) { i -> if (i in 600 until 660) null else 150 })
        val full = TrackMath.stats(run(1800, 2.5) { 150 })
        // 2.5 m a second at 2.5 beats a second = 1.0 m a beat with or without the short gap
        assertEquals(1.0, full.mPerBeat!!, 0.01)
        assertEquals(1.0, short.mPerBeat!!, 0.01)
        // the band silent for 10 of the 30 minutes: under 90 % covered, no figure (it was 1.5 m a beat before)
        val long = TrackMath.stats(run(1800, 2.5) { i -> if (i in 600 until 1200) null else 150 })
        assertNull(long.mPerBeat)
        val (d, cover) = TrackMath.heartDistance(run(1800, 2.5) { i -> if (i in 600 until 1200) null else 150 })
        assertEquals(2.0 / 3.0, cover, 0.01)
        assertEquals(1200 * 2.5, d, 30.0)
    }

    // ------------------------------------------------------------ C-5 time zones and day lengths

    /** The phone moves from UTC to India (+5:30) while the app lives: the next reading lands at India's local second. */
    @Test fun c5_theLiveStoreFollowsAZoneChange() {
        val was = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val dir = tmp.newFolder("liveheart")
            val st = LiveHeartStore(dir)
            val t0 = LocalDate.of(2026, 12, 12).atTime(3, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
            st.onBpm(t0, 80) // 03:00 UTC
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            st.onBpm(t0 + 60_000L, 90) // 03:01 UTC = 08:31 in India
            st.flush()
            val india = st.seconds(LocalDate.of(2026, 12, 12))!!
            assertEquals(90, india[(8 * 60 + 31) * 60].toInt() and 0xFF)
            assertEquals(24 * 3600, india.size)
        } finally {
            TimeZone.setDefault(was)
        }
    }

    /** A spring-forward day has 23 hours: the phone's minutes are 1,380 long and the last hour is not cut off. */
    @Test fun c5_phoneMinutesUseTheRealDayLength() {
        val z = ZoneId.of("Europe/Berlin")
        val d = LocalDate.of(2026, 3, 29) // clocks go forward at 02:00
        val start = d.atStartOfDay(z).toInstant().toEpochMilli()
        val s = (0..1380 step 5).map { m -> CounterSample(start + m * 60_000L, 1000L + m * 10L) }
        val out = PhoneMinutes.of(s, d, z)!!
        assertEquals(1380, out.size)
        assertTrue(out[1375] >= 0) // 23:55 local, minute 1,375 of the day
        assertEquals(1500, PhoneMinutes.of((0..1500 step 5).map { m -> CounterSample(LocalDate.of(2026, 10, 25).atStartOfDay(z).toInstant().toEpochMilli() + m * 60_000L, m * 10L) }, LocalDate.of(2026, 10, 25), z)!!.size)
    }

    // ------------------------------------------------------------ C-6 / C-24 outside actions

    /** Another app's RECORD intent only opens the app, unless automation is on and the app is unlocked; own doors run it. */
    @Test fun c6_anotherAppCannotStartARecordingWithAutomationOff() {
        assertTrue(OutGate.doing(OutActions.RECORD, null))
        assertTrue(OutGate.doing(null, "airlive://do/workout"))
        assertTrue(OutGate.doing(Nudges.OPEN_CIRCUIT, null))
        assertFalse(OutGate.doing(OutActions.SCREEN, "airlive://screen/1/stress"))
        assertFalse(OutGate.doing("android.intent.action.VIEW", "airlive://signin?code=x"))
        val R = OutGate.Verdict.RUN
        val O = OutGate.Verdict.OPEN_ONLY
        assertEquals(O, OutGate.decide(doing = true, ownDoor = false, automationOn = false, locked = false, demo = false))
        assertEquals(R, OutGate.decide(doing = true, ownDoor = false, automationOn = true, locked = false, demo = false))
        assertEquals(O, OutGate.decide(doing = true, ownDoor = false, automationOn = true, locked = true, demo = false))
        assertEquals(R, OutGate.decide(doing = true, ownDoor = true, automationOn = false, locked = false, demo = false))
        assertEquals(R, OutGate.decide(doing = false, ownDoor = false, automationOn = false, locked = true, demo = false))
    }

    /** Demo mode runs nothing from outside: not an own door, not the automation door. */
    @Test fun c24_demoModeRunsNoOutsideAction() {
        assertEquals(OutGate.Verdict.OPEN_ONLY, OutGate.decide(doing = true, ownDoor = true, automationOn = true, locked = false, demo = true))
        assertTrue(AutoRules.held(demo = true, locked = false)!!.startsWith("demo mode"))
        assertTrue(AutoRules.held(demo = false, locked = true)!!.contains("locked"))
        assertNull(AutoRules.held(demo = false, locked = false))
    }

    // ------------------------------------------------------------ C-7 private files

    /** The old external folder: recordings and exports move in, GPX and share copies go, the folder ends empty. */
    @Test fun c7_oldExternalFilesMoveInOrGo() {
        val ext = tmp.newFolder("ext")
        val files = tmp.newFolder("files")
        java.io.File(ext, "airlive-20261201-0700.csv").writeText("time_utc,bpm\n")
        java.io.File(ext, "airlive-band-20261201-0701.txt").writeText("band")
        java.io.File(ext, "air-live-2026-12-01.gpx").writeText("<gpx/>")
        java.io.File(ext, "share").apply { mkdirs() }.resolve("poster.png").writeText("x")
        java.io.File(ext, "export").apply { mkdirs() }.resolve("airlive-export-2026-12-01-0300.zip").writeText("z")
        val (moved, _) = AppFiles.moveOut(ext, java.io.File(files, "rec"), java.io.File(files, "export"))
        assertEquals(3, moved)
        assertTrue(java.io.File(files, "rec/airlive-20261201-0700.csv").exists())
        assertTrue(java.io.File(files, "export/airlive-export-2026-12-01-0300.zip").exists())
        assertEquals(0, ext.list()!!.size)
    }

    /** Delete all: trails, tracks, recordings, the doing and phone-steps logs go; a recording still running keeps its files. */
    @Test fun c7_deleteAllTakesTheTrailsTracksAndLogs() {
        val root = tmp.newFolder("root")
        val live = java.io.File(root, "rec").apply { mkdirs() }.resolve("airlive-now.csv").apply { writeText("x") }
        java.io.File(root, "rec/airlive-old.csv").writeText("x")
        java.io.File(root, "trails").apply { mkdirs() }.resolve("2026-12-01.csv").writeText("x")
        java.io.File(root, "tracks").apply { mkdirs() }.resolve("index.csv").writeText("x")
        for (n in listOf("doing.csv", "phonesteps.csv", "towns.csv")) java.io.File(root, n).writeText("x")
        java.io.File(root, "places.csv").writeText("home")
        AppFiles.wipeHistory(root, setOf(live.absolutePath))
        assertTrue(live.exists())
        assertFalse(java.io.File(root, "rec/airlive-old.csv").exists())
        assertFalse(java.io.File(root, "trails/2026-12-01.csv").exists())
        assertFalse(java.io.File(root, "tracks/index.csv").exists())
        for (n in listOf("doing.csv", "phonesteps.csv", "towns.csv")) assertFalse(n, java.io.File(root, n).exists())
        assertTrue(java.io.File(root, "places.csv").exists()) // their named places are a setting, not history
    }

    // ------------------------------------------------------------ C-8 / C-10

    /** C-8: in the number styles a word hyphen becomes U+2011 (tnum leaves it narrow); a minus sign or a dash stays. */
    @Test fun c8_wordHyphensStayNarrow() {
        assertEquals("10\u2011second", Hyphen.narrow("10-second"))
        assertEquals("Wi\u2011Fi", Hyphen.narrow("Wi-Fi"))
        assertEquals("-3", Hyphen.narrow("-3"))
        assertEquals("5 - 7", Hyphen.narrow("5 - 7"))
        assertFalse(AirType.secondary.fontFeatureSettings!!.contains("tnum"))
        assertFalse(AirType.label.fontFeatureSettings!!.contains("tnum"))
        assertFalse(AirType.bodyStrong.fontFeatureSettings!!.contains("tnum"))
        assertTrue(AirType.num.fontFeatureSettings!!.contains("tnum"))
    }

    /** C-10: Settings or History keep no screen on, no GPS and no top refresh rate; record, live and Show do what they need. */
    @Test fun c10_onlyTheLivePagesKeepTheScreenOnAndGps() {
        assertFalse(ScreenUse.keepsScreenOn("Trends"))
        assertFalse(ScreenUse.keepsScreenOn("settings"))
        // round 7 C-161: the recording's page while it records, a test's page while it runs (no longer by the route alone)
        assertTrue(ScreenUse.keepsScreenOn("record", recording = true))
        assertTrue(ScreenUse.keepsScreenOn("live"))
        assertTrue(ScreenUse.keepsScreenOn("show"))
        assertTrue(ScreenUse.keepsScreenOn("test:breathe", object : LabRun { override val kind = "breathe" }, running = true))
        assertFalse(ScreenUse.wantsLocation("Trends", visible = true, recording = false))
        assertTrue(ScreenUse.wantsLocation("record", visible = true, recording = false))
        assertFalse(ScreenUse.wantsLocation("record", visible = false, recording = false))
        assertTrue(ScreenUse.wantsLocation("settings", visible = false, recording = true))
        assertFalse(ScreenUse.beatsMove("settings"))
        assertTrue(ScreenUse.beatsMove("Heart"))
    }

    // ------------------------------------------------------------ C-15

    /** Readings at 08:00 and 13:00, sync at 12:30: an even-pace share, said as "about"; a reading 5 min before is exact. */
    @Test fun c15_aSpreadGuessIsAboutNotExact() {
        val h = 3600_000L
        val wide = PhoneSteps.since(listOf(CounterSample(8 * h, 1000), CounterSample(13 * h, 3000)), 12 * h + 30 * 60_000L)!!
        assertTrue(wide.about)
        assertFalse(wide.exact)
        assertEquals(200, wide.steps)
        val near = PhoneSteps.since(listOf(CounterSample(12 * h + 25 * 60_000L, 2800), CounterSample(12 * h + 35 * 60_000L, 3000)), 12 * h + 30 * 60_000L)!!
        assertTrue(near.exact)
        assertFalse(near.about)
    }

    /** C-16: at 00:10 the band's day read yesterday evening does not tick today's steps or floors. */
    @Test fun c16_yesterdaysDayTicksNothingToday() {
        val z = ZoneId.of("Asia/Kolkata")
        val today = LocalDate.of(2026, 12, 12)
        assertFalse(DayGamesMath.readToday(today.minusDays(1).atTime(23, 50).atZone(z).toInstant(), today, z))
        assertTrue(DayGamesMath.readToday(today.atTime(0, 10).atZone(z).toInstant(), today, z))
        assertFalse(DayGamesMath.readToday(null, today, z))
    }

    // ------------------------------------------------------------ C-17

    private fun flatWalk(noise: Double): List<Pt> {
        val r = java.util.Random(17)
        return (0 until 3600).map { i -> Pt(1_000_000L + i * 1000L, 47.0 + i * 1.4 / 111_000.0, 8.0, 5f, 400 + (r.nextDouble() * 2 - 1) * noise, 1.4f) }
    }

    /** A flat hour's walk with GPS height wandering +-8 m: no phantom hills (the old 3 m dead band counted hundreds). */
    @Test fun c17_aFlatWalkClimbsAlmostNothing() {
        val pts = flatWalk(8.0)
        val (gps, approx) = TrackMath.climbOf(pts, emptyList())
        assertTrue("gps $gps", gps < 10.0)
        assertTrue(approx)
        assertTrue("old ${TrackMath.climb(TrackMath.anchors(pts))}", TrackMath.climb(TrackMath.anchors(pts)) > 100.0) // the control
        // with the barometer (flat: 1000 hPa steady), its climb is used and not marked approximate
        val hpa = pts.map { it.t to 1000f }
        val (baro, approx2) = TrackMath.climbOf(pts, hpa)
        assertTrue("baro $baro", baro < 1.0)
        assertFalse(approx2)
        assertFalse(TrackMath.stats(pts, hpa = hpa).climbApprox)
    }

    // ------------------------------------------------------------ C-18

    /** At 10:00 today's steps are not ranked against whole days; yesterday is. Resting heart rate (not a sum) ranks today. */
    @Test fun c18_aSumWaitsForTheDayToEnd() {
        val today = LocalDate.of(2026, 12, 12)
        assertTrue(Ranks.waitsForDayEnd("steps" in Metrics.GROWS, today, today))
        assertFalse(Ranks.waitsForDayEnd("steps" in Metrics.GROWS, today.minusDays(1), today))
        assertFalse(Ranks.waitsForDayEnd("rest" in Metrics.GROWS, today, today))
    }

    // ------------------------------------------------------------ C-19

    /** At 60 bpm: frames only in the first 360 ms after a beat, then a wait to the next; still = once a second. */
    @Test fun c19_theWallpaperDrawsOnlyAroundBeats() {
        assertEquals(33L, PulseShape.nextFrameMs(100, 60, still = false))
        assertEquals(500L, PulseShape.nextFrameMs(500, 60, still = false))
        assertEquals(1_000L, PulseShape.nextFrameMs(100, 60, still = true))
        assertEquals(2_000L, PulseShape.nextFrameMs(0, null, still = false))
        // frames in a minute at 60 bpm: about 11 per beat instead of 30 a second
        var t = 0L
        var frames = 0
        while (t < 60_000L) { frames++; t += PulseShape.nextFrameMs(PulseShape.sinceBeat(t, 60), 60, false) }
        assertTrue("frames $frames", frames in 600..800)
    }

    // ------------------------------------------------------------ C-21

    /** A band off the skin (contact false) gives no fresh beat; unknown contact (null) still counts. */
    @Test fun c21_noSkinContactIsNoFreshBeat() {
        assertNull(RecoveryDetector.freshBpm(true, 120, 0, false))
        assertEquals(120, RecoveryDetector.freshBpm(true, 120, 0, null))
        assertEquals(120, RecoveryDetector.freshBpm(true, 120, 0, true))
        assertNull(RecoveryDetector.freshBpm(true, 120, 5, true))
    }

    // ------------------------------------------------------------ C-23

    /** The beat clock starts near now, so a float second count keeps millisecond steps (from 0 it lost them after days of uptime). */
    @Test fun c23_theBeatClockStartsWhenItFirstRuns() {
        val start = Band.clockStartNanos // Band first: its start is set when it is first touched
        val t = ((System.nanoTime() - start) / 1e9).toFloat()
        assertTrue("t $t", t >= 0f && t < 3600f)
        assertTrue((t + 0.001f) != t)
    }

    // ------------------------------------------------------------ C-25

    /** (b) the build with no network says so; (c) the zone explainer follows the source in use. */
    @Test fun c25_wordsFollowWhatIsReallyThere() {
        assertTrue(TvAddr.noPortWhy(false).startsWith("This build has no network"))
        assertTrue(TvAddr.noPortWhy(true).startsWith("Another app"))
        assertTrue(Zones(40, 60).howWords("z").startsWith("Maximum = 220"))
        assertTrue(Zones(40, 60, realMax = 191).howWords("z").startsWith("Maximum = the highest heart rate"))
        assertTrue(Zones(40, 60, threshold = 165).howWords("z").contains("threshold heart rate (165 bpm"))
        assertFalse(Zones(40, 60, realMax = 191).caveatWords().contains("220"))
    }

    // ------------------------------------------------------------ P-1

    /** No trophy, flag, checkered flag or star icon anywhere in the app's code (PRO-CHART-BRIEF's Never list). */
    @Test fun p1_noTrophyFlagOrStarIcons() {
        val dir = java.io.File("src/main/java/app/small/airlive")
        assertTrue(dir.absolutePath, dir.isDirectory)
        val banned = Regex("""Icons\.\w+\.(EmojiEvents|SportsScore|Flag|Star|StarBorder|StarOutline|StarHalf|MilitaryTech|WorkspacePremium)\b""")
        val hits = dir.listFiles()!!.filter { it.name.endsWith(".kt") }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if (banned.containsMatchIn(l)) "${f.name}:${i + 1}" else null }
        }
        assertEquals(emptyList<String>(), hits)
    }

    // ------------------------------------------------------------ P-2, P-3

    /** The games and plans speak in pro words: no raid, quest, bingo, board, badge, win, level-up or step-back words on screen. */
    @Test fun p3_noGameWordsOnScreen() {
        val files = listOf("ClearDayGames.kt", "DayGames.kt", "ClearGames.kt", "ClearShow.kt", "ClearActivity.kt", "ClearPlans.kt")
        val lit = Regex(""""((?:[^"\\]|\\.)*)"""")
        val banned = Regex("""(?<![.\w])(raids?|quests?|bingo|boards?|badges?|win moments|level up|step back)\b""", RegexOption.IGNORE_CASE)
        val hits = files.flatMap { n ->
            java.io.File("src/main/java/app/small/airlive/$n").readLines().mapIndexedNotNull { i, l ->
                val t = l.trim()
                if (t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")) return@mapIndexedNotNull null
                lit.findAll(l).map { it.groupValues[1] }.filter { ' ' in it }.firstOrNull { banned.containsMatchIn(it) }?.let { "$n:${i + 1} $it" }
            }
        }
        assertEquals(emptyList<String>(), hits)
    }

    // ------------------------------------------------------------ P-4

    /** The Setup line is true for each build: the network build names what goes out; the offline build only the safety text. */
    @Test fun p4_theSetupLineIsTrueForEachBuild() {
        val net = SetupWords.stays(true)
        assertTrue(net, net.startsWith("Your health data stays on this phone.") && "safety text" in net && "Map tiles" in net)
        assertFalse(net.contains("Nothing leaves"))
        assertEquals("Nothing leaves this phone except a safety text you set up.", SetupWords.stays(false))
    }

    // ------------------------------------------------------------ P-5

    /** G24: predictive back is on, the Steps goal bar is one shared piece on Today and in the Steps page, over CLEAR's 300 ms. */
    @Test fun p5_theGoalBarGrowsIntoItsPage() {
        assertTrue(java.io.File("src/main/AndroidManifest.xml").readText().contains("android:enableOnBackInvokedCallback=\"true\""))
        val today = java.io.File("src/main/java/app/small/airlive/ClearToday.kt").readText()
        val steps = java.io.File("src/main/java/app/small/airlive/ClearActivity.kt").readText()
        assertTrue(today.contains("grow = GROW_STEPS") && steps.contains("GROW_STEPS)"))
        assertEquals(300, Motion.SCREEN)
        val app = java.io.File("src/main/java/app/small/airlive/ClearApp.kt").readText()
        assertTrue(app.contains("PredictiveBackHandler") && app.contains("SharedTransitionLayout") && app.contains("seek.seekTo("))
    }

    // ------------------------------------------------------------ P-9

    /** X5 keeps averages, so its labels say average. */
    @Test fun p9_anAverageIsCalledAnAverage() {
        assertEquals("Average punches a round", Dash.seriesDefs().first { it.key == ArcadeKeys.PUNCHES }.name)
        assertEquals("Average drop after a round", Dash.seriesDefs().first { it.key == ArcadeKeys.BOX_DROP }.name)
        val src = java.io.File("src/main/java/app/small/airlive/ClearArcade.kt").readText()
        assertTrue(src.contains("\"Best average a round\"") && src.contains("\"Best average drop after a round\""))
    }

    // ------------------------------------------------------------ P-10

    /** One made-up state: Heart and Sleep (the day), Trends (the history) and the dashboard show one resting rate and one night. */
    @Test fun p10_oneRestingRateAndOneNightOnEveryTab() {
        val s = CS.ui
        val ins = s.insight!!
        val rec = ins.year.first { it.date == ins.today }
        val day = s.day!!
        assertEquals(day.restingHr, kotlin.math.round(rec.rest!!).toInt())
        assertEquals(day.sleepMin, rec.night!!.asleep)
        assertEquals(rec.rest!!, Hist34.data("rest").at(ins.today)!!, 1e-9)
        assertEquals(rec.night!!.asleep / 60.0, Hist34.data("sleep").at(ins.today)!!, 1e-9)
        val v = Dash.seriesVals(s, ins.today, Sample34.zone, emptyMap())
        assertEquals(rec.rest!!, v.getValue("s:rest").num!!, 1e-9)
        assertEquals(rec.night!!.asleep / 60.0, v.getValue("s:sleep").num!!, 1e-9)
    }

    /** The real path: the day summary picks last night and today's resting rate as the history's day line does. */
    @Test fun p10_theDaySummaryPicksTheHistorysNight() {
        val z = ZoneId.of("Asia/Kolkata")
        val d = LocalDate.of(2026, 12, 6)
        val start = d.atStartOfDay(z).toInstant()
        fun at(min: Int) = start.plusSeconds(min * 60L)
        val src = "com.fitbit.FitbitMobile"
        val rows = listOf(
            HcRow(Kind.SLEEP, src, at(-60), at(7 * 60), 450.0),          // the night, 8 h in bed
            HcRow(Kind.SLEEP, src, at(14 * 60), at(14 * 60 + 40), 35.0), // a nap after it
            HcRow(Kind.RESTING_HR, src, at(6 * 60), at(6 * 60), 57.0),
            HcRow(Kind.RESTING_HR, src, at(12 * 60), at(12 * 60), 58.4),
            HcRow(Kind.STEPS, src, at(9 * 60), at(9 * 60 + 10), 900.0),
        )
        val b = BandHistory.summarize(rows, start, at(19 * 60))
        assertEquals(450, b.sleepMin)
        assertEquals(58, b.restingHr)
        val (night, _) = DayMath.nightAndNaps(d, z, listOf(Sleep(at(-60), at(7 * 60), 450), Sleep(at(14 * 60), at(14 * 60 + 40), 35)))
        assertEquals(night!!.asleep, b.sleepMin)
        assertEquals(kotlin.math.round((57.0 + 58.4) / 2).toInt(), b.restingHr)
    }

    // ------------------------------------------------------------ P-13, P-14

    /** P-13: one way to write a length of time: "8 h", never "8 h 0 m"; minutes alone under an hour. */
    @Test fun p13_oneDurationFormat() {
        val nb = '\u00A0'
        assertEquals("8${nb}h", Fmt.dur(480))
        assertEquals("7${nb}h${nb}11${nb}m", Fmt.dur(431))
        assertEquals("45${nb}min", Fmt.dur(45))
        assertFalse(Fmt.dur(120).contains("0${nb}m"))
    }

    /** P-14: a personal best row says what the best is, not "Personal best" again. */
    @Test fun p14_aBestSaysWhatItIs() {
        assertEquals("Longest held off", bestTitle(GameKeys.PURSUER))
        assertEquals("Fastest median reaction", bestTitle(GameKeys.REACTION))
        assertEquals("Smoothest run", bestTitle(GameKeys.SURFER))
        assertEquals("Most seconds in band", bestTitle(GameKeys.ZONE))
    }
}
