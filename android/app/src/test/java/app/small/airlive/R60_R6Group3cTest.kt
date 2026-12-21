package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Clock

/*
 * 6.0 critic round 6, group 3 (fork C): P-96 (legends and big text), P-97 (U2 on HEART > Ready for today and Tools),
 * P-98 (F35, X11 to X16 reachable in REDLINE), P-99 (Body weather on Ready for today), P-100 (Live heart, one subject,
 * one heartbeat figure) and C-139 (no 5.x pins, order or hidden set in Tools). Pages are built as the app builds them
 * and their strings read (LocalShown); each frame is also a render for the group-5 shots.
 */
class R60_R6Group3cTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun src(name: String): String = File("src/main/java/app/small/airlive/$name").readText()

    /** The strings a REDLINE page draws, at [clock] and [scale]. */
    private fun shown(name: String, st: UiState, tab: Int, stack: List<String>, clock: Clock = sampleClock, scale: Float = 1f): List<String> {
        val got = ArrayList<String>()
        paparazzi.frame(9000, scale)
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
        File(R4Pages.dir, "r6c-$name.txt").writeText(got.joinToString("\n"))
        return got
    }

    private fun List<String>.has(w: String) = any { it.equals(w, ignoreCase = true) }
    private fun List<String>.hasIn(w: String) = any { it.contains(w, ignoreCase = true) }
    private fun UiState.with(key: String, v: String) = copy(out = out.copy(prefs = out.prefs + (key to v)))

    // ---------------------------------------------------------------- P-96

    @Test fun p96NoLegendIsCutAndBigTextStartsAtOnePointThree() {
        // the LapBoard legend (WEEK's 4 guidelines, HEART's 7 mornings) and the heart graph's legend wrap: no line cap
        val lap = src("RedlineKit.kt").substringAfter("fun LapBoard(").substringBefore("\nfun ")
        assertFalse(Regex("T\\(goalText[^\\n]*maxLines").containsMatchIn(lap))
        val legend = src("ClearHeartData.kt").substringAfter("private fun Legend(col").substringBefore("\n}\n")
        assertFalse(legend, legend.contains("maxLines"))
        // Live heart's day card: two lines for its subtitle from exactly x1.3 ("Heart rate · …" was cut at 1.3)
        assertTrue(src("ClearHeartHome.kt").contains("val bigText = LocalDensity.current.fontScale >= 1.3f"))
        // WEEK priced at x1.3: the whole guideline legend is drawn, the sleep need in it
        val week = shown("p96week13", RedPack.priced, 4, emptyList(), scale = 1.3f)
        assertTrue(week.joinToString(" | ").take(900), week.any { it.startsWith("All 4") && it.endsWith("no sitting over 60 min on 5 days") })
    }

    // ---------------------------------------------------------------- P-97

    @Test fun p97ReadyForTodayAsksBeforeTheScore() {
        val clock = RedMoments.at(8, 10)
        val st = RedMoments.morning
        val r = st.insight!!.readiness!!
        // the page opens on the five ratings; the score is held back
        val page = shown("p97ask", st, 1, listOf("readiness"), clock)
        assertTrue(page.joinToString(" | ").take(400), page.has("How do you feel?"))
        assertFalse(page.hasIn("of 100"))
        assertFalse(page.any { it == "${r.score}" })
        // HEART's row asks too, never with the score
        val heart = shown("p97heart", st, 1, emptyList(), clock)
        assertTrue(heart.has(RL_READY_ASK))
        assertFalse(heart.any { it.startsWith("${r.score} · ") })
        // Tools > Now "This morning" leads with the same card (the slot measures the guess before its other candidates; the
        // dump's order is the measuring order, so the slot's code is read for the place)
        val tools = shown("p97tools", st, 0, listOf(RL_TOOLS_ROUTE), clock)
        assertTrue(tools.has("How do you feel?") && tools.has("Now"))
        val slot = src("RedlineToday.kt").substringAfter("private fun RlMomentSlot").substringBefore("\n}\n")
        assertTrue(slot.indexOf("drawn += \"guess\"") in 0 until slot.indexOf("for (id in ids)"))
    }

    @Test fun p97RatedShowsTheScoreWithTheAgreementLine() {
        val clock = RedMoments.at(8, 10)
        val st = RedMoments.rated
        val gs = st.out.board.guesses
        val g = gs.last { it.date == RedMoments.today }
        val page = shown("p97rated", st, 1, listOf("readiness"), clock)
        assertFalse(page.has("How do you feel?"))
        assertTrue(page.hasIn("of 100"))
        assertTrue(page.hasIn("You felt ${g.ready} of 5"))
        val words = GuessAgree.words(GuessMath.stats(gs, st.insight?.year.orEmpty(), RedMoments.today), gs.count { it.score != null })
        assertTrue(words, page.has(words))
        // the words themselves
        assertEquals("How your feeling and the score agree shows from ${GuessMath.MIN} rated mornings · 3 so far", GuessAgree.words(null, 3))
        // no rated morning yet: the Guess page's empty text names the REDLINE place
        val none = RedSample.full.let { it.copy(out = it.out.copy(board = it.out.board.copy(guesses = emptyList()))) }
        val guess = shown("p97guessEmpty", none, 1, listOf(Daily.ROUTE + "guess"))
        assertTrue(guess.has(GuessAgree.EMPTY))
        assertFalse(guess.hasIn("Rate a morning on Today"))
    }

    // ---------------------------------------------------------------- P-98, C-139

    @Test fun p98TheCatchUpScreensAndOnThisDayHaveVisibleRows() {
        val st = RedSample.full
        val week = shown("p98week", st, 4, emptyList())
        assertTrue(week.has(RlCatch.WEEK_TITLE))
        assertTrue(week.has(RlCatch.DAY_TITLE))
        // MOVE > Steps today: race, pace lines and the plan (X11 to X13)
        assertTrue(shown("p98steps", st, 0, listOf("steps")).has(RlCatch.PACE_TITLE))
        // X15 opens from WEEK, and X16's streaks from it
        assertTrue(shown("p98weekCatch", st, 4, listOf(X414b.ROUTE + "catch/week")).has("On-par streaks"))
        // F35: a page of its own, the same date a month and a year ago beside today
        val o = st.insight!!.onThisDay
        val otd = shown("p98onThisDay", st, 4, listOf(RL_MORE_ROUTE + "onthisday"))
        val m = o?.month?.takeIf { OnThisDayWords.has(it) }
        if (m != null) {
            assertTrue(otd.has("A month ago"))
            m.stepsAll?.let { assertTrue(otd.has(Fmt.count(it))) }
        } else assertTrue(otd.hasIn("Nothing to set beside today yet"))
        // the slot's own rule: the every-day cards are never in it, each has its REDLINE place
        val ids = MomentSlot.ids(TODAY_CARDS.map { it.first }, emptyList(), emptyList(), emptySet(), false, emptyList())
        for (d in MomentSlot.DAILY) assertFalse(d, d in ids)
        assertTrue(src("Board.kt").contains("REDLINE has no pin board, so each has"))
    }

    @Test fun c139ToolsReadsNo5xPinsOrderOrHiddenSet() {
        val code = src("RedlineToday.kt").substringAfter("private fun rlMomentIds").substringBefore("\n}\n")
        assertFalse(code, code.contains("BoardKeys.PINS") || code.contains("BoardKeys.ORDER") || code.contains("BoardKeys.HIDDEN"))
        assertFalse(RL_NOW_EMPTY.contains("pinned"))
        assertFalse(src("RedlineToday.kt").contains("in your order"))
        // the evening's Tools are the same whatever 5.x stored (a hidden data check, pins, an order)
        val clock = RedMoments.at(23, 0)
        val plain = shown("c139plain", RedMoments.evening, 0, listOf(RL_TOOLS_ROUTE), clock)
        val set = RedMoments.evening.with(BoardKeys.HIDDEN, "datacheck,sleepop").with(BoardKeys.PINS, "spikes").with(BoardKeys.ORDER, "spikes,closegap")
        assertEquals(plain, shown("c139set", set, 0, listOf(RL_TOOLS_ROUTE), clock))
    }

    // ---------------------------------------------------------------- P-99

    @Test fun p99BodyWeatherDrawsOnReadyForToday() {
        val on = RedSample.full.with(BoardKeys.G26_SKY, "1")
        val r = on.insight!!.readiness!!
        val off = on.insight!!.offDay != null
        val ad = on.insight!!.advice
        // the sky follows the day's call, the pill's word beside it (P-94): never a clear sky beside "Take it easy"
        val sky = skyOf(r, off, ad)!!
        if (ReadyWords.word(r, off, ad) == "Take it easy") assertEquals(BodySky.CLOUD, sky)
        val page = shown("p99skyOn", on, 1, listOf("readiness"))
        assertTrue(page.has(sky.title))
        assertTrue(page.has(ReadyWords.pill(r, off, ad).second))
        assertFalse(shown("p99skyOff", RedSample.full, 1, listOf("readiness")).has(sky.title))
        // the switch names where the sky is
        val show = shown("p99switch", on, 1, listOf("show:weather"))
        assertTrue(show.has(RlSky.TITLE))
        assertFalse(show.has("Body weather on Today"))
    }

    // ---------------------------------------------------------------- P-100

    @Test fun p100LiveHeartIsOneSubjectWithOneBeatsFigure() {
        val st = RedSample.full
        val live = shown("p100live", st, 1, listOf(RL_HEART_NOW_ROUTE))
        for (gone in listOf("Strain today", "Record a session", "Mark a moment", "Monitor mode", "Calories, live (estimate)", "Heartbeats today and since you started"))
            assertFalse(gone, live.has(gone))
        assertFalse(live.hasIn("in zones 1 to 5"))
        for (row in listOf("Zone minutes", "Strain", "Heartbeats", "Calories, live")) assertTrue(row, live.has(row))
        // one heartbeat figure: the row here, the Heartbeats page and the Heart graph's total
        val graph = shown("p100graph", st, 1, listOf("heartgraph"))
        val total = graph.first { it.startsWith("about ") && it.endsWith(" (estimate)") }.removePrefix("about ").removeSuffix(" (estimate)")
        assertTrue("$total " + live.joinToString(" | ").takeLast(600), live.has(total))
        val beats = shown("p100beats", st, 1, listOf(RL_MORE_ROUTE + "beats"))
        assertTrue(beats.has(total))
        // the live line reads the minutes Zones counts: never "no live stretch yet" beside Zones' live minutes
        val h = st.heartToday!!
        val n = minOf(h.upTo, h.minutes)
        val liveMin = (0 until n).count { h.srcAt(it) == HrSrc.LIVE }
        assertTrue(liveMin > 0)
        assertFalse(live.hasIn("after its first full minute"))
        assertTrue(Fmt.dur(liveMin) + " | " + live.filter { it.contains(" live") }.joinToString(" | "), live.any { it.contains("${Fmt.dur(liveMin)} live") })
        val zones = shown("p100zones", st, 1, listOf("zones"))
        assertTrue(zones.filter { it.contains(" live") }.joinToString(" | "), zones.any { it.contains("${Fmt.dur(liveMin)} live") })
        // the other subjects' pages and Tools' new row
        assertTrue(shown("p100strain", st, 1, listOf(RL_MORE_ROUTE + "strain")).has("Strain today"))
        assertTrue(shown("p100calories", st, 1, listOf(RL_MORE_ROUTE + "calories")).hasIn("Calories, live"))
        val tools = shown("p100tools", st, 0, listOf(RL_TOOLS_ROUTE))
        assertTrue(tools.has("Mark a moment"))
        assertTrue(shown("p100mark", st, 0, listOf(RL_MORE_ROUTE + "mark")).has("Shake to mark"))
    }
}
