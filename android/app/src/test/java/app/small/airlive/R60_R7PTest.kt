package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Clock

/*
 * Air Live critic round 7, fork P: Body weather says the picture's own rule and draws a sky (P-111), Show's Body weather
 * holds the score back until this morning is rated (P-110), Steps today's catch-up row sits under its chart (P-119), and the
 * samples that contradicted themselves on the sheet (P-123: the phone's steps since the sync, the older weeks' active
 * minutes, the kept sleep scores on Sleep rhythm). Pages are built as the app builds them and their strings read
 * (LocalShown, dumps in airlive-r4-pages as r7p-<name>.txt). Made-up sample data only.
 */
class R60_R7PTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun src(name: String): String = File("src/main/java/app/small/airlive/$name").readText()

    /** The strings a REDLINE page draws at [clock]. */
    private fun shown(name: String, st: UiState, tab: Int, stack: List<String>, clock: Clock = sampleClock): List<String> {
        val got = ArrayList<String>()
        paparazzi.frame(9000)
        try {
            paparazzi.snapshot(name) {
                AirTheme(true, look = AirLook.REDLINE) {
                    CompositionLocalProvider(
                        LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                        LocalDark provides true, LocalShown provides got, LocalHeartDays provides SampleHeart.days,
                    ) { ClearApp(st, noop40, tab, stack, null, null) }
                }
            }
        } finally { LookNow.look = AirLook.CLEAR }
        File(R4Pages.dir, "r7p-$name.txt").writeText(got.joinToString("\n"))
        return got
    }

    private fun List<String>.has(w: String) = any { it.equals(w, ignoreCase = true) }
    private fun List<String>.hasIn(w: String) = any { it.contains(w, ignoreCase = true) }
    private fun List<String>.at(w: String) = indexOfFirst { it.equals(w, ignoreCase = true) }
    private fun UiState.with(key: String, v: String) = copy(out = out.copy(prefs = out.prefs + (key to v)))

    // ---------------------------------------------------------------- P-111: the words are the picture's rule

    @Test fun p111SwitchWordsAreTheSkysOwnRule() {
        // REDLINE's switch and CLEAR's say the same rule: the day's call, never the score's height
        val clear = Regex("SwitchRow\\(\"Body weather on Today\", \"([^\"]+)\"").find(src("ClearShowViz.kt"))!!.groupValues[1]
        for (w in listOf(RlSky.SUB, clear)) {
            for (part in listOf("clear on a ready day", "a few clouds on a steady day", "cloud on a take-it-easy day", "a storm on an off day"))
                assertTrue("$part: $w", w.contains(part))
            assertFalse(w, w.contains("readiness is high") || w.contains("when it is low"))
        }
        // and each call draws the sky the words name (ReadyWords.word: the pill's verdict)
        val r = RedSample.full.insight!!.readiness!!
        assertEquals(BodySky.CLEAR, skyOf(r.copy(label = "READY"), false, Advice("PUSH", emptyList())))
        assertEquals(BodySky.FAIR, skyOf(r.copy(label = "READY"), false, Advice("NORMAL", emptyList())))
        assertEquals(BodySky.CLOUD, skyOf(r.copy(score = 84, label = "READY"), false, Advice("EASY", emptyList())))
        assertEquals(BodySky.STORM, skyOf(r.copy(score = 84, label = "READY"), true, Advice("PUSH", emptyList())))
    }

    @Test fun p111EachSkysLineNamesItsCall() {
        assertTrue(BodySky.CLEAR.line.startsWith("Ready today"))
        assertTrue(BodySky.FAIR.line.startsWith("Steady today"))
        assertTrue(BodySky.CLOUD.line.startsWith("Take it easy today"))
        assertTrue(BodySky.STORM.line.startsWith("Off-day signs"))
        for (k in BodySky.entries) assertFalse(k.line, k.line.contains("Readiness is", ignoreCase = true))
        // the sample's morning: 84 under a "Take it easy" call is clouded over, and the Show page's (i) says why
        val ins = RedSample.full.insight!!
        val r = ins.readiness!!
        assertEquals("EASY", ins.advice?.call)
        assertEquals(BodySky.CLOUD, skyOf(r, ins.offDay != null, ins.advice))
        val weather = src("ClearShowViz.kt").substringAfter("fun ShowWeather(").substringBefore("\n}\n")
        assertTrue(weather.contains("never the score alone"))
        assertFalse(weather.contains("a sun when it is high"))
    }

    @Test fun p111TheSkyIsAHorizonByTheCallThatHoldsStillInLite() {
        val clear = SkyLook.of(BodySky.CLEAR)
        val fair = SkyLook.of(BodySky.FAIR)
        val cloud = SkyLook.of(BodySky.CLOUD)
        val storm = SkyLook.of(BodySky.STORM)
        assertTrue(clear.sun && clear.clouds == 0 && !clear.rain && clear.glow == Rl.YELLOW)
        assertTrue(fair.sun && fair.clouds in 1..2 && !fair.rain)
        assertTrue(!cloud.sun && cloud.clouds >= 3 && !cloud.rain)
        assertTrue(!storm.sun && storm.clouds >= 3 && storm.rain && storm.glow == Rl.RED)
        // a horizon gradient: every sky is darker at the top than on its horizon, and a ready dawn is the brightest
        for (k in BodySky.entries) {
            val l = SkyLook.of(k)
            assertTrue(k.name, l.at(0f).luminance() < l.at(1f).luminance())
        }
        assertTrue(clear.horizon.luminance() > cloud.horizon.luminance())
        // the layers drift at their own speeds (the near one fastest) and wrap within a lap; still never moves
        assertTrue(SkyLook.speed(0) < SkyLook.speed(1) && SkyLook.speed(1) < SkyLook.speed(2))
        for (t in listOf(0f, 1f, 37.5f, 3_600f)) for (i in 0..2) assertEquals(0f, SkyLook.drift(t, SkyLook.speed(i), still = true), 0f)
        val d = SkyLook.drift(100f, SkyLook.speed(0), still = false)
        assertTrue(d > 0f && d < 1f)
        assertTrue(SkyLook.drift(1_000f, SkyLook.RAIN, still = false) in 0f..1f)
        // the strip: no clip-art box, still under Remove animations, Lite and auto-lite, drawn behind the words
        val strip = src("ClearShowViz.kt").substringAfter("fun TodaySky(").substringBefore("\n}\n")
        assertFalse(strip.contains("132.dp"))
        assertTrue(strip.contains("LocalStill.current") && strip.contains("LocalLook.current.lite") && strip.contains("Lite.on"))
        assertTrue(strip.contains("matchParentSize") && strip.contains("drawHorizon"))
        assertFalse(src("ClearShowViz.kt").contains("fun DrawScope.cloud("))
    }

    @Test fun p111ReadyForTodayAndShowSayTheCallBesideTheSky() {
        val on = RedSample.full.with(BoardKeys.G26_SKY, "1")
        val ins = on.insight!!
        val sky = skyOf(ins.readiness!!, ins.offDay != null, ins.advice)!!
        val page = shown("p111ready", on, 1, listOf("readiness"))
        assertTrue(page.has(sky.title))
        assertTrue(page.has(readinessWords(ins.advice, ins.readiness)!!.first))
        assertFalse(page.hasIn("Readiness is low"))
        val show = shown("p111show", on, 1, listOf("show:weather"))
        assertTrue(show.has(RlSky.SUB))
        assertFalse(show.hasIn("when readiness is high"))
    }

    // ---------------------------------------------------------------- P-110: Show's Body weather before the rating

    @Test fun p110ShowWeatherHoldsTheScoreUntilThisMorningIsRated() {
        val clock = RedMoments.at(8, 10)
        val asking = RedMoments.morning.with(BoardKeys.G26_SKY, "1")
        val r = asking.insight!!.readiness!!
        val page = shown("p110ask", asking, 1, listOf("show:weather"), clock)
        assertFalse(page.joinToString(" | "), page.hasIn("${r.score} of 100"))
        for (p in r.parts) assertFalse("${p.name} ${p.points} of ${p.max}", page.has("${p.points} of ${p.max}"))
        assertTrue(page.has(RlSkyAsk.VALUE) && page.has(RlSkyAsk.SUB))
        assertTrue(page.has(RL_READY_ASK))
        // the same gate as HEART > Ready for today, which asks first at this moment
        assertTrue(shown("p110readiness", asking, 1, listOf("readiness"), clock).none { it == "${r.score}" })
        // rated: the score and its reasons are back
        val rated = RedMoments.rated.with(BoardKeys.G26_SKY, "1")
        val rr = rated.insight!!.readiness!!
        val after = shown("p110rated", rated, 1, listOf("show:weather"), clock)
        assertTrue(after.has("${rr.score} of 100"))
        assertFalse(after.has(RlSkyAsk.VALUE))
        assertTrue(after.has("The reasons"))
    }

    // ---------------------------------------------------------------- P-119: the catch-up row under the top chart

    @Test fun p119CatchUpRowSitsUnderTheTopChart() {
        val page = shown("p119steps", RedSample.full, 0, listOf("steps"))
        val row = page.at(RlCatch.PACE_TITLE)
        val legend = page.at("Your usual day")
        val bars = page.at("Steps every 10 minutes")
        val kcal = page.at("Calories burned")
        assertTrue("legend $legend row $row: " + page.take(40), legend >= 0 && row > legend)
        assertTrue("row $row bars $bars", bars > row)
        assertTrue("row $row calories $kcal", kcal > row)
        assertEquals(1, page.count { it.equals(RlCatch.PACE_TITLE, true) })
        // the row names the ghost line it sits under
        assertTrue(RlCatch.PACE_SUB.contains("your usual day"))
        // a past day has no race to open
        assertFalse(shown("p119past", RedSample.pastDay, 0, listOf("steps")).has(RlCatch.PACE_TITLE))
    }

    // ---------------------------------------------------------------- P-123: the samples agree with themselves

    @Test fun p123OnePhoneCountSinceTheBandsSync() {
        val st = RedSample.full
        val race = st.out.catchUp.row(CatchKind.STEPS)!!
        assertEquals(st.phoneGap!!.steps.toInt(), race.phone)
        val steps = shown("p123steps", st, 0, listOf("steps"))
        val i = steps.indexOfFirst { it == "This phone since then" }
        assertTrue(i >= 0)
        val phone = steps.drop(i).first { it.matches(Regex("(about )?[0-9,]+")) }
        val catch = shown("p123catch", st, 0, listOf(X414b.ROUTE + "catch"))
        // the race names the phone's steps only when there are some (round 7: never "counted 0 more")
        if (phone == "0") assertFalse(catch.joinToString(" | ").take(1500), catch.any { it.contains("this phone counted") })
        else assertTrue(catch.joinToString(" | ").take(1500), catch.any { it.contains("this phone counted $phone more since the band's last sync") })
    }

    @Test fun p123OlderWeeksHoldAFewActiveMinutes() {
        val z = Sample34.zones
        // the brisk stretch counts as moderate minutes; the sample's own walk (98 to 107 bpm) does not
        for (b in 112..115) assertEquals(1, ActiveRule.points(b, z))
        assertEquals(0, ActiveRule.points(107, z))
        val wk = RedSample.full.out.catchUp.week(CatchKind.ACTIVE)!!
        val usual = wk.days.map { it.usual?.median }
        assertTrue("usual $usual", usual.count { it == 0.0 } == 0 && usual.all { it != null })
        assertTrue("a few minutes, never a big number: $usual", usual.filterNotNull().all { it in 5.0..90.0 })
        // this week (from Monday) keeps the sample's own minutes: its days read as everywhere else
        for (d in wk.days.filter { it.past }) {
            val m = Sample34.minutes(d.date)!!
            val own = CatchMath.dayMins(m, z, d.date.atStartOfDay(Sample34.zone).toInstant().toEpochMilli()).active?.toDouble()
            assertEquals(d.date.toString(), own, d.value)
        }
        assertFalse(CatchShots.monday.isAfter(wk.days.first().date))
        // and WEEK's catch-up page never reads "usual 0 min"
        val page = shown("p123week", RedSample.full, 4, listOf(X414b.ROUTE + "catch/week"))
        assertTrue(page.hasIn(" min"))
        assertFalse(page.joinToString(" | ").take(1500), page.hasIn("usual 0 min"))
    }

    @Test fun p123SleepRhythmReadsTheKeptSleepScores() {
        val st = RedSample.full
        val from = Sample34.today.minusDays(WorstNight.WEEKS * 7L)
        assertTrue(st.out.exp.scores.isNotEmpty())
        // one store: what SLEEP's score range reads, its last 8 weeks, as ExperimentsAndroid hands it over
        assertEquals(st.sleepScores.filterKeys { !it.isBefore(from) }, st.out.exp.scores)
        val page = shown("p123rhythm", st, 3, listOf("rhythm"))
        assertFalse(page.hasIn("Sleep scores are not kept for these nights yet"))
        assertTrue(page.joinToString(" | ").takeLast(900), page.any { Regex("score \\d+").containsMatchIn(it) })
    }
}
