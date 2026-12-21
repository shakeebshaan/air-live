package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live critic round 7, fork H, phase B2: HEART's head and pages (P-112, P-115, P-116, P-118, P-121). Made-up sample
 * data only.
 */

/** P-121: the usual band's plate placed off the line and the newest point (usualPlateSpot, pure). */
class R60_R7HB2Test {
    // a 1000 px plot from x 40, the band 200..260 (y grows down), a 300 x 40 plate
    private val w = 300f; private val h = 40f; private val side = 8f; private val top = 200f; private val bottom = 260f
    private val gap = 4f; private val edge = 10f; private val dotR = 20f
    private val minX = 40f; private val maxX = 1040f; private val minY = -60f; private val maxY = 400f

    private fun spot(lines: List<List<Pair<Float, Float>?>>, dot: Pair<Float, Float>?, marks: List<FloatArray> = emptyList()) =
        usualPlateSpot(w, h, side, top, bottom, gap, edge, marks, dot, dotR, lines, minX, maxX, minY, maxY)

    /** The plate's box (its surface beside the words) crossed by none of [lines]. */
    private fun clearOf(at: Pair<Float, Float>, lines: List<List<Pair<Float, Float>?>>): Boolean = lines.none { s ->
        s.zipWithNext().any { (a, c) -> a != null && c != null && segHitsBox(a.first, a.second, c.first, c.second, at.first - side, at.second, at.first + w + side, at.second + h) }
    }

    private fun covers(at: Pair<Float, Float>, dot: Pair<Float, Float>): Boolean =
        dot.first + dotR > at.first - side && dot.first - dotR < at.first + w + side && dot.second + dotR > at.second && dot.second - dotR < at.second + h

    private fun guide(x: Float) = listOf(x to 0f, x to maxY)

    @Test fun p121TheRestingSwingKeepsItsStrokes() {
        // on the band's top edge for 20 days, then a swing up and back near the newest day (the scrub's dot and guide on it)
        val series = (0..18).map { (40f + it * 33f) to top } + listOf(700f to 230f, 760f to 300f, 820f to 60f, 880f to 300f, 940f to 330f, 1000f to 220f)
        val dot = 1000f to 220f
        val lines = listOf(series, guide(1000f))
        val at = spot(lines, dot)
        assertNotNull(at)
        assertTrue("the plate hides a stroke at $at", clearOf(at!!, lines))
        assertFalse(covers(at, dot))
        assertEquals("the band's left end, above it", (minX + edge) to (top - h - gap), at)
    }

    @Test fun p121TheNewestPointJustOverTheBandStaysInSight() {
        // inside the band all month, the newest night just above its top at the right end
        val series = (0..28).map { (40f + it * 33f) to 230f } + (1000f to 190f)
        val dot = 1000f to 190f
        val lines = listOf(series, guide(1000f))
        val at = spot(lines, dot)!!
        assertFalse("the plate covers the newest point at $at", covers(at, dot))
        assertTrue(clearOf(at, lines))
    }

    @Test fun p121AboveTheBandCrossedTheLeftEndBelowIt() {
        // the line runs over the band's top edge the whole width (a spike every other day): every spot above it is crossed
        val series = (0..16).map { (40f + it * 60f) to if (it % 2 == 0) top else 150f }
        val dot = 1000f to top
        val lines = listOf(series, guide(1000f))
        val at = spot(lines, dot)!!
        assertEquals("the band's left end, below it", (minX + edge) to (bottom + gap), at)
        assertTrue(clearOf(at, lines))
    }

    @Test fun p121NeverOverAMarkWord() {
        // a mark word at the band's left end, above and below: the plate moves along the band
        val marks = listOf(floatArrayOf(30f, 140f, 420f, 200f), floatArrayOf(30f, 260f, 420f, 320f))
        val series = (0..28).map { (40f + it * 33f) to 230f }
        val at = spot(listOf(series), null, marks)!!
        assertTrue(marks.none { (l, t, r, b) -> at.first < r && l < at.first + w && at.second < b && t < at.second + h })
    }

    @Test fun p121cEveryBandSpotCrossedThePlateGoesOneRowOut() {
        // the line swings over and under the band the whole month (at x 1.3 the Highest word also took the one clear spot):
        // every spot beside the band is crossed, one plate row further out is clear, so the plate hides no stroke
        val series = (0..16).map { (40f + it * 60f) to if (it % 2 == 0) 175f else 285f }
        val dot = 1000f to 175f
        val lines = listOf(series, guide(1000f))
        val at = spot(lines, dot)!!
        assertTrue("the plate hides a stroke at $at", clearOf(at, lines))
        assertEquals("the band's left end, one row above", (minX + edge) to (top - 2 * (h + gap)), at)
    }

    @Test fun p121bThePeakWordRisesBesideItsPointRatherThanCoverAnEarlierTip() {
        // the Highest peak near the plot's top, an earlier plateau just under its height to the left, the newest point below
        // and right: above is out of the plot, below is on the dot, beside to the left covers the plateau; the word goes to
        // the left corner raised to the plot's top, where no line runs
        val series = listOf(110f to 60f, 130f to 20f, 145f to 20f, 155f to 50f, 170f to 14f, 190f to 40f)
        val dot = 190f to 40f
        val at = markLabelSpot(170f, 14f, 30f, 12f, 10f, listOf(series), 0f, 200f, 0f, 100f, dot, 6f)
        assertEquals(130f to 0f, at)
        assertTrue(series.zipWithNext().none { (a, c) -> segHitsBox(a.first, a.second, c.first, c.second, at.first - 2f, at.second - 2f, at.first + 32f, at.second + 14f) })
    }

    @Test fun p121bTheMarkWordKeepsOffTheNewestPoint() {
        // "Highes●": the Highest peak near the plot's top (no room above it) with the newest day just after it; the spot
        // under the peak covered the newest point's dot (the scrub's dot, drawn there by default)
        val series = listOf(100f to 50f, 140f to 40f, 170f to 20f, 182f to 34f)
        val dot = 182f to 34f
        val r = 6f
        val (x, y) = markLabelSpot(170f, 20f, 30f, 12f, 10f, listOf(series), 0f, 200f, 0f, 100f, dot, r)
        assertFalse("over the newest point at ($x, $y)", dot.first + r > x && dot.first - r < x + 30f && dot.second + r > y && dot.second - r < y + 12f)
        assertTrue("inside the plot", x >= 0f && x + 30f <= 200f && y >= 0f && y + 12f <= 100f)
        // a clear spot is still the first one (above a high with room), the dot elsewhere changes nothing
        val high = listOf(0f to 60f, 10f to 40f, 20f to 60f)
        assertEquals(0f to 18f, markLabelSpot(10f, 40f, 20f, 12f, 10f, listOf(high), 0f, 200f, 0f, 100f, 150f to 80f, r))
    }

    // ---------------------------------------------------------------- P-116

    @Test fun p116StrainSaysWhichStartItCountsFrom() {
        val base = RedSample.full
        val from = base.sessionFrom!!
        assertEquals("Since the recording started, " + heartClock(from), liveSince(base))
        // no recording since Air Live opened: the points run from the opening
        val opened = base.copy(recording = false, trackStart = null, sessions = emptyList())
        assertEquals("Since Air Live opened, " + heartClock(from), liveSince(opened))
        assertTrue(liveSince(opened.copy(recording = true)).startsWith("Since the recording started, "))
        assertEquals("Since the band linked", liveSince(base.copy(sessionFrom = null)))
    }

    // ---------------------------------------------------------------- P-118

    @Test fun p118OneInputBothStores() {
        val g = Guess(LocalDate.of(2026, 12, 18), listOf(2, 3, 4, 3, 4), 84)
        val x = rateActs(g)
        assertEquals("the five ratings: U2's file", OutCmd.Board(BoardCmd.Rate(g)), x.board)
        assertEquals("the morning mood: the Quick log's file, the feeling U2 calls \"You felt 4 of 5\"", PhoneCmd.Habit(FeelKinds.MOOD + g.ready), x.mood)
        assertEquals(g, Guess.parse(g.line()))
    }
}

/** P-112, P-115, P-116, P-118: the pages as the app draws them (REDLINE dumps in %TEMP%/airlive-r4-pages). */
class R60_R7HB2PagesTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun p112TheReadinessHeadSaysTheCallOnce() {
        val clock = RedMoments.at(8, 10)
        val st = R6Shots.rated
        val ins = st.insight!!
        val r = ins.readiness!!
        val ad = ins.advice
        val page = paparazzi.shownOf("r7hb-p112", st, 1, listOf("readiness"), clock)
        val i = page.indexOfFirst { it.equals("What it is made of", true) }
        assertTrue(page.joinToString(" | ").take(1500), i > 0)
        val head = page.take(i)
        assertTrue("the pill: " + head, head.any { it.equals(ReadyWords.pill(r, ins.offDay != null, ad).second, true) })
        assertFalse("the call twice: " + head, head.any { it.equals(readinessWords(ad, r)!!.first, true) })
        assertTrue("when, with how: " + head, head.contains("This morning · Worked out on this phone"))
        assertFalse(head.contains("This morning"))
    }

    @Test fun p115HistoryOnceWhileANumberPageUnderHeartLoads() {
        val st = RedSample.full.let { it.copy(hist = it.hist.copy(open = null, data = null)) }
        for (route in listOf("readiness", "hrv", "stress")) {
            val page = paparazzi.shownOf("r7hb-p115-$route", st, 1, listOf(route))
            assertEquals("$route: " + page.joinToString(" | ").takeLast(500), 1, page.count { it.equals("History", true) })
        }
    }

    @Test fun p116StrainNamesWhatItsLivePointsCount() {
        val st = RedSample.full
        val at = heartClock(st.sessionFrom!!)
        val page = paparazzi.shownOf("r7hb-p116", st, 1, listOf(RL_MORE_ROUTE + "strain"))
        assertTrue(page.joinToString(" | "), page.any { it.startsWith("Since the recording started, $at: ") && it.endsWith(" points, not synced yet") })
        assertFalse(page.any { it.startsWith("Live since") })
    }

    @Test fun p118TheMorningRatingsAnswerTheQuickLogMood() {
        val clock = RedMoments.at(8, 10)
        val zone = ZoneId.systemDefault()
        val st0 = RedMoments.rated
        val g = st0.out.board.guesses.last { it.date == RedMoments.today }
        // the rating's own Quick log entry at 08:05, as "Show my scores" stores it (rateActs); no other mood tap that morning
        val kind = (rateActs(g).mood as PhoneCmd.Habit).kind
        val at = RedMoments.today.atTime(8, 5).atZone(zone).toInstant().toEpochMilli()
        val habits = st0.phone.habits.filter { !(it.second.startsWith(FeelKinds.MOOD) && DayClock.dayOfMs(it.first, zone) == RedMoments.today) } + (at to kind)
        val st = st0.copy(phone = st0.phone.copy(habits = habits))
        val tools = paparazzi.shownOf("r7hb-p118", st, 0, listOf(RL_TOOLS_ROUTE), clock)
        assertTrue(tools.joinToString(" | ").take(2500), tools.any { it.equals("Mood", true) })
        assertTrue(tools.joinToString(" | ").take(2500), tools.contains("From your morning ratings: you felt ${g.ready} of 5"))
    }
}
