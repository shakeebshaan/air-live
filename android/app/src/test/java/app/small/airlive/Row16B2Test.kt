package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

/*
 * Air Live 5.2 row 16, fork B2: the critic round-2 fixes on the heart graph (C-34, C-46, C-49 d), one clock (P-18) and
 * the first start's empty graph (P-22). The drawing order of C-34 is shown by Row16B2ShotsTest.
 */
class Row16B2Test {
    private val src = File("src/main/java/app/small/airlive")
    private fun main(name: String) = File(src, name).readText()

    // ---------------------------------------------------------------- P-18: one clock

    @Test fun p18_theHeartGraphReadsTheSame24HourClockAsEveryOtherScreen() {
        val z = ZoneId.of("Asia/Kolkata")
        val t = ZonedDateTime.of(2026, 12, 6, 18, 33, 0, 0, z)
        val c = Clock12(true, z)
        assertEquals(Fmt.clock(t.toLocalTime()), c.hm(t.toInstant().toEpochMilli()))
        assertEquals("18:33", c.hm(t.toInstant().toEpochMilli()))
        assertEquals("06:00", c.tick(t.withHour(6).withMinute(0).toInstant().toEpochMilli(), false))
        assertEquals("00:00", c.tick(t.withHour(0).withMinute(0).toInstant().toEpochMilli(), false))
    }

    @Test fun p18_noScreenBuildsA12HourClockFromThePhonesSetting() {
        val files = src.listFiles { f -> f.name.endsWith(".kt") }!!
        assertTrue("no screen reads the phone's 12 / 24-hour setting", files.none { it.readText().contains("is24HourFormat") })
        val made = files.flatMap { f -> Regex("""\bClock12\(([^,()]*),""").findAll(f.readText()).map { f.name to it.groupValues[1].trim() }.toList() }
            .filter { it.second != "val h24: Boolean" }
        assertTrue("the graphs build their clock somewhere", made.isNotEmpty())
        assertTrue("every Clock12 the app builds is 24 h: $made", made.all { it.second == "true" })
    }

    // ---------------------------------------------------------------- C-46: canvas words in the number styles

    @Test fun c46_theScrubReadoutsZoneWordsDrawANarrowHyphen() {
        val l2 = "Zone 1 · ${ZONE_WORDS[1]} · from your band"
        val n = Hyphen.narrow(l2)
        assertFalse(n.contains('-'))
        assertTrue(n.contains("Warm‑up"))
        // every measure in the tnum canvas styles of the day graph goes through the narrowing helper
        val s = main("ClearDayHeart.kt")
        assertFalse("readout text measured without Hyphen.narrow", Regex("""tm\.measure\([^\n]*READ[12]\)""").containsMatchIn(s))
        assertFalse("axis words measured without Hyphen.narrow", Regex("""tm\.measure\([^\n]*\.words, AXIS\)""").containsMatchIn(s))
        assertTrue(Regex("""tm\.tnum\(l2, READ2\)""").containsMatchIn(s))
    }

    // ---------------------------------------------------------------- C-49 (d): the zone label's clear place, no boxing

    /** The P-12 search as it was (an ArrayList of every point in the band), the reference for the float-array one. */
    private fun oldClearX(xs: FloatArray, ys: FloatArray, n: Int, w: Float, top: Float, bot: Float, from: Float, plotR: Float, dp: Float): Float {
        val band = ArrayList<Float>()
        for (i in 0 until n) if (ys[i] >= top - 2f * dp && ys[i] <= bot + 2f * dp) band += xs[i]
        if (band.isEmpty()) return from
        var cx = from
        while (cx + w <= plotR - 4f * dp) {
            val c0 = cx; val c1 = cx + w
            if (band.none { it >= c0 - 3f * dp && it <= c1 + 3f * dp }) return cx
            cx += 6f * dp
        }
        return from
    }

    private fun newClearX(xs: FloatArray, ys: FloatArray, n: Int, w: Float, top: Float, bot: Float, from: Float, plotR: Float, dp: Float): Float {
        val out = FloatArray(n)
        val k = ProGeo.inBand(xs, ys, n, top - 2f * dp, bot + 2f * dp, out)
        if (k == 0) return from
        var cx = from
        while (cx + w <= plotR - 4f * dp) {
            if (!ProGeo.anyIn(out, k, cx - 3f * dp, cx + w + 3f * dp)) return cx
            cx += 6f * dp
        }
        return from
    }

    @Test fun c49d_theFloatArraySearchFindsTheSamePlaceAsTheListOne() {
        val r = Random(16)
        repeat(400) {
            val n = r.nextInt(0, 1_500)
            val dp = 2.75f
            val plotL = 120f; val plotR = 1_040f
            // a day's line: x in time order, y wandering, some gaps
            val xs = FloatArray(n) { i -> plotL + (plotR - plotL) * i / maxOf(1, n - 1) }
            var y = 300f
            val ys = FloatArray(n) { y = (y + r.nextFloat() * 40f - 20f).coerceIn(40f, 560f); y }
            val keep = (0 until n).filter { r.nextFloat() > 0.1f }
            val kx = FloatArray(keep.size) { xs[keep[it]] }
            val ky = FloatArray(keep.size) { ys[keep[it]] }
            val top = r.nextFloat() * 500f
            val bot = top + 40f
            val w = 60f + r.nextFloat() * 300f
            val from = plotL + 4f * dp
            assertEquals(oldClearX(kx, ky, kx.size, w, top, bot, from, plotR, dp), newClearX(kx, ky, kx.size, w, top, bot, from, plotR, dp), 0f)
        }
    }

    @Test fun c49d_anyInIsABinarySearchOverSortedXs() {
        val xs = floatArrayOf(1f, 3f, 5f, 9f, 20f, 0f, 0f)
        assertTrue(ProGeo.anyIn(xs, 5, 4f, 6f))
        assertFalse(ProGeo.anyIn(xs, 5, 6f, 8.9f))
        assertTrue(ProGeo.anyIn(xs, 5, 20f, 21f))
        assertFalse(ProGeo.anyIn(xs, 5, 20.5f, 30f))   // the unused tail is never read
        assertFalse(ProGeo.anyIn(xs, 0, 0f, 100f))
        assertTrue(ProGeo.anyIn(xs, 5, -5f, 1f))
    }

    // ---------------------------------------------------------------- P-22: the first start's empty graph

    @Test fun p22_withNothingConnectedOrGrantedTheGraphSaysWhatToTurnOn() {
        val fresh = Round1States.firstStart
        assertTrue("first start: no band, no Health Connect", heartNoSource(fresh))
        assertFalse("a connected band feeds the graph", heartNoSource(fresh.copy(connected = true)))
        assertFalse("Health Connect feeds the graph", heartNoSource(fresh.copy(setup = fresh.setup.copy(snap = SetupSamples.afterDialogs))))
        assertFalse(heartNoSource(CS.ui))
        assertTrue(HEART_NO_SOURCE.startsWith("Connect your band or turn on Health Connect"))
        // the line is a key of all three tables (the graph looks it up through LocalWords)
        for (l in AppLang.entries.filter { it != AppLang.EN }) for (w in listOf(HEART_NO_SOURCE, HEART_NOTHING_YET)) assertTrue("${l.name}: $w", Lang.words(l)!!.has(w))
    }
}
