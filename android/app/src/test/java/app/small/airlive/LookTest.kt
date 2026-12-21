package app.small.airlive

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 4.13 V12 sunlight mode: the palette's contrast, the settings and the light sensor's switch (made-up readings). */
class LookTest {

    // ---------------------------------------------------------------- the palette

    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun dist(a: Color, b: Color): Double {
        val dr = (a.red - b.red) * 255.0; val dg = (a.green - b.green) * 255.0; val db = (a.blue - b.blue) * 255.0
        return sqrt(dr * dr + dg * dg + db * db)
    }

    @Test fun everyTextAndGroundPairReadsInSunlight() {
        val c = SunAir
        val grounds = listOf("bg" to c.bg, "surface" to c.surface, "surface2" to c.surface2)
        for ((g, ground) in grounds) {
            assertTrue("text on $g ${ratio(c.text, ground)}", ratio(c.text, ground) >= 7.0)
            assertTrue("text2 on $g ${ratio(c.text2, ground)}", ratio(c.text2, ground) >= 7.0)
            for ((n, fg) in listOf("accent" to c.accent, "good" to c.good, "watch" to c.watch, "low" to c.low, "live" to c.live,
                    "series" to c.series, "seriesPrev" to c.seriesPrev)) {
                assertTrue("$n on $g ${ratio(fg, ground)}", ratio(fg, ground) >= 4.5)
            }
        }
        // the pills and buttons: each word on its own container
        assertTrue(ratio(c.onAccent, c.accent) >= 7.0)
        assertTrue(ratio(c.onAccentC, c.accentC) >= 7.0)
        assertTrue(ratio(c.good, c.goodC) >= 4.5)
        assertTrue(ratio(c.watch, c.watchC) >= 4.5)
        assertTrue(ratio(c.low, c.lowC) >= 4.5)
        for (g in listOf(c.accentC, c.goodC, c.watchC, c.lowC, c.usualBand)) assertTrue("text2 on a tint", ratio(c.text2, g) >= 7.0)
        // near-white grounds, black text
        assertTrue(c.surface.luminance() > 0.95f && c.bg.luminance() > 0.85f)
        assertEquals(Color.Black, c.text)
        assertFalse(c.dark)
    }

    @Test fun linesAreStrongerThanTheLightPalette() {
        val s = SunAir; val l = LightAir
        assertTrue(ratio(s.outline, s.surface) > ratio(l.outline, l.surface))
        assertTrue(ratio(s.divider, s.surface) > ratio(l.divider, l.surface))
        assertTrue(ratio(s.grid, s.surface) > ratio(l.grid, l.surface))
        assertTrue("outline 3:1", ratio(s.outline, s.surface) >= 3.0)
        // every accent and status colour is darker than LightAir's
        for ((a, b) in listOf(s.accent to l.accent, s.good to l.good, s.watch to l.watch, s.low to l.low, s.live to l.live)) {
            assertTrue(a.luminance() < b.luminance())
        }
    }

    @Test fun zonesAndSleepStagesStayApart() {
        val s = SunAir; val l = LightAir
        // zones: darker as the effort rises, each 3:1 on the card, neighbours at least as far apart as in LightAir
        val lightMin = (0 until 4).minOf { dist(l.z[it], l.z[it + 1]) }
        for (i in 0 until 5) assertTrue("zone ${i + 1}", ratio(s.z[i], s.surface) >= 3.0)
        for (i in 0 until 4) {
            assertTrue("zone ${i + 1} vs ${i + 2}", dist(s.z[i], s.z[i + 1]) >= lightMin)
            assertTrue(s.z[i].luminance() > s.z[i + 1].luminance())
        }
        val st = listOf(s.deep, s.core, s.rem, s.awake)
        val lt = listOf(l.deep, l.core, l.rem, l.awake)
        fun minPair(c: List<Color>) = c.indices.flatMap { i -> (i + 1 until c.size).map { j -> dist(c[i], c[j]) } }.min()
        assertTrue(minPair(st) >= minPair(lt))
        for (c in st) assertTrue(ratio(c, s.surface) >= 3.0)
    }

    @Test fun sunlightBeatsDarkSkinsAndSky() {
        for (skin in Skin.entries) for (dark in listOf(false, true)) for (sky in listOf(null, SkyPhase.NIGHT, SkyPhase.DAY)) {
            assertEquals(SunAir, airColors(dark, skin, sky, sun = true))
        }
        // off: exactly the palettes as before
        assertEquals(LightAir, airColors(false))
        assertEquals(DarkAir, airColors(true))
        assertEquals(airColors(true, Skin.NEON), airColors(true, Skin.NEON, null, false))
        assertNotEquals(LightAir, SunAir)
    }

    // ---------------------------------------------------------------- the settings

    private fun out(vararg p: Pair<String, String>, look: LookUi = LookUi(ready = true, hasSensor = true)) = OutUi(prefs = p.toMap(), look = look)

    @Test fun modesFromPrefs() {
        assertEquals(SunMode.OFF, Sunlight.mode(out()))
        assertEquals(SunMode.ON, Sunlight.mode(out(Sunlight.MODE to "on")))
        assertEquals(SunMode.AUTO, Sunlight.mode(out(Sunlight.MODE to "auto")))
        assertEquals(SunMode.OFF, Sunlight.mode(out(Sunlight.MODE to "nonsense")))
        // a phone with no light sensor is never on Automatic
        assertEquals(SunMode.OFF, Sunlight.mode(out(Sunlight.MODE to "auto", look = LookUi(hasSensor = false, autoOn = true))))
        assertFalse(Sunlight.on(out(Sunlight.MODE to "auto", look = LookUi(hasSensor = false, autoOn = true))))
        // not looked yet: Automatic stays chosen, off until the switch turns on
        assertEquals(SunMode.AUTO, Sunlight.mode(out(Sunlight.MODE to "auto", look = LookUi())))
    }

    @Test fun onFollowsTheMode() {
        assertFalse(Sunlight.on(out()))
        assertTrue(Sunlight.on(out(Sunlight.MODE to "on")))
        assertFalse(Sunlight.on(out(Sunlight.MODE to "auto")))
        assertTrue(Sunlight.on(out(Sunlight.MODE to "auto", look = LookUi(hasSensor = true, autoOn = true))))
        // Off ignores a switch left on
        assertFalse(Sunlight.on(out(Sunlight.MODE to "off", look = LookUi(hasSensor = true, autoOn = true))))
    }

    @Test fun brightnessSteps() {
        assertEquals(10_000, Sunlight.lux(out()))
        assertEquals(40_000, Sunlight.lux(out(Sunlight.LUX to "40000")))
        assertEquals(10_000, Sunlight.lux(out(Sunlight.LUX to "12345")))
        assertEquals(20_000, Sunlight.step(10_000, true))
        assertEquals(5_000, Sunlight.step(10_000, false))
        assertEquals(5_000, Sunlight.step(5_000, false))
        assertEquals(40_000, Sunlight.step(40_000, true))
        assertEquals(20_000, Sunlight.step(777, true))
        assertEquals("12,300 lux", Sunlight.luxWords(12_300f))
    }

    // ---------------------------------------------------------------- the switch (made-up readings, ms)

    @Test fun onAfterThreeSecondsAbove() {
        val sw = SunSwitch()
        assertFalse(sw.feed(0, 9_000f, 10_000))
        assertFalse(sw.pending)
        assertFalse(sw.feed(1_000, 12_000f, 10_000))
        assertTrue(sw.pending)
        assertFalse(sw.feed(3_999, 15_000f, 10_000))
        assertTrue(sw.feed(4_000, 14_000f, 10_000))
        assertFalse(sw.pending)
    }

    @Test fun aDipResetsTheWait() {
        val sw = SunSwitch()
        sw.feed(0, 12_000f, 10_000)
        sw.feed(2_000, 9_500f, 10_000) // back below: start again
        assertFalse(sw.pending)
        sw.feed(2_500, 11_000f, 10_000)
        assertFalse(sw.tick(5_400, 10_000))
        assertTrue(sw.tick(5_500, 10_000)) // the sensor reports only changes: the tick lands it
    }

    @Test fun offAfterTenSecondsBelowSeventyPercent() {
        val sw = SunSwitch(on = true)
        // between 70 % and the set brightness: stays on however long (no flicker at the edge)
        assertTrue(sw.feed(0, 8_000f, 10_000))
        assertTrue(sw.tick(60_000, 10_000))
        assertFalse(sw.pending)
        assertTrue(sw.feed(61_000, 6_000f, 10_000))
        assertTrue(sw.pending)
        assertTrue(sw.tick(70_999, 10_000))
        assertFalse(sw.tick(71_000, 10_000))
        // a cloud for 5 seconds does not switch it off
        val sw2 = SunSwitch(on = true)
        sw2.feed(0, 3_000f, 10_000)
        sw2.feed(5_000, 30_000f, 10_000)
        assertTrue(sw2.tick(20_000, 10_000))
    }

    @Test fun theSetBrightnessMoves() {
        val sw = SunSwitch()
        sw.feed(0, 25_000f, 20_000)
        assertTrue(sw.tick(3_000, 20_000))
        // now set to 40,000: 25,000 is under 70 % of it (28,000): off after 10 s
        sw.tick(4_000, 40_000)
        assertTrue(sw.pending)
        assertFalse(sw.tick(14_000, 40_000))
    }

    @Test fun resetForgetsTheReading() {
        val sw = SunSwitch()
        sw.feed(0, 50_000f, 10_000)
        sw.reset()
        assertFalse(sw.pending)
        assertFalse(sw.tick(10_000, 10_000)) // no reading: nothing changes
        sw.reset(true)
        assertTrue(sw.on)
    }

    @Test fun privacySaysWhatIsKeptAndNothingLeaves() {
        assertTrue(LookText.PRIVACY.contains("private storage"))
        assertTrue(LookText.PRIVACY.contains("nothing leaves"))
        assertFalse(LookText.PRIVACY.contains('!'))
    }
}
