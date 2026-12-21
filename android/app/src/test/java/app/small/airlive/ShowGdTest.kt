package app.small.airlive

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 5.2 G-d: G15 sky colours (sun angle, tint, contrast, moving rain, the switch) and G4 liquid rings (level, tilt, spring). */
class ShowGdTest {

    // ---------------------------------------------------------------- the switch

    @Test fun skyColoursAreOffByDefaultAndRoundTrip() {
        assertFalse(AppSettings().skyTint)
        val on = AppSettings(appearance = Appearance.SKY, skyTint = true, look = AirLook.REDLINE) // round 4 P-51: a saved Clear opens as REDLINE
        assertEquals(on, AppSettings.parse(on.line()))
        // a line written before 5.2 (16 fields) keeps the switch off
        val old = AppSettings(appearance = Appearance.SKY, moments = true).line().split(',').take(16).joinToString(",")
        assertFalse(AppSettings.parse(old).skyTint)
        assertEquals(AppSettings().copy(skyTint = true), AppSettings().with(SettingCmd.SkyTint(true)))
    }

    // ---------------------------------------------------------------- the sun's height

    @Test fun theSunIsAtTheHorizonAtSunriseAndSunsetAndHighestAtNoon() {
        val utc = ZoneOffset.UTC
        for ((lat, lon) in listOf(46.5 to 9.5, 28.6 to 77.2, -33.9 to 151.2, 0.0 to 0.0)) for (date in listOf(LocalDate.of(2026, 12, 6), LocalDate.of(2026, 6, 21), LocalDate.of(2026, 3, 20))) {
            val (rise, set) = Sun.times(date, lat, lon, utc)!!
            val (eRise, upRise) = SunAngle.at(rise, lat, lon)
            val (eSet, upSet) = SunAngle.at(set, lat, lon)
            // sunrise and sunset are when the sun's centre is 0.833 degrees below the horizon (refraction + its radius)
            assertEquals("rise $lat $date", -0.833, eRise, 0.6)
            assertEquals("set $lat $date", -0.833, eSet, 0.6)
            assertTrue("rising in the morning", upRise)
            assertFalse("setting in the evening", upSet)
            val noon = (rise + set) / 2
            val (eNoon, _) = SunAngle.at(noon, lat, lon)
            assertTrue("noon is the day's highest", eNoon > SunAngle.at(noon - 3_600_000, lat, lon).first && eNoon > SunAngle.at(noon + 3_600_000, lat, lon).first)
        }
        // Delhi, 14 Dec: noon height = 90 - latitude - 23.2 (the sun's declination) = about 38 degrees
        val (r, s) = Sun.times(LocalDate.of(2026, 12, 14), 28.6, 77.2, utc)!!
        assertEquals(38.2, SunAngle.at((r + s) / 2, 28.6, 77.2).first, 0.6)
    }

    // ---------------------------------------------------------------- the tint

    @Test fun warmRoundSunriseAndSunsetBlueByDayNothingAtNight() {
        for (base in listOf(LightAir, DarkAir)) {
            assertNull("night", SkyTint.tone(-12.0, true, base))
            assertNull("deep twilight", SkyTint.tone(-7.5, false, base))
            val dawn = SkyTint.tone(2.0, true, base)!!
            val dusk = SkyTint.tone(2.0, false, base)!!
            val day = SkyTint.tone(40.0, true, base)!!
            assertEquals("sunrise", dawn.words); assertEquals("sunset", dusk.words); assertEquals("daylight", day.words)
            assertTrue("dawn is warm", dawn.bar.red > dawn.bar.blue)
            assertTrue("dusk is warm", dusk.bar.red > dusk.bar.blue)
            assertTrue("day is blue", day.bar.blue > day.bar.red)
            // light: golden hour is amber; dark (after Sky turns dark at sunset): a plum glow
            if (!base.dark) assertTrue("dusk is more amber than dawn", dusk.bar.green - dusk.bar.blue > dawn.bar.green - dawn.bar.blue)
            else assertTrue("dusk is plum", dusk.bar.blue > dusk.bar.green)
            // the bar carries more of the sky than the ground
            assertTrue(dist(dawn.bar, base.surface) > dist(dawn.ground, base.bg))
        }
    }

    @Test fun theTintChangesSmoothlyMinuteByMinute() {
        // the sun climbs at most about a quarter of a degree a minute: a step that small never jumps the colour
        for (base in listOf(LightAir, DarkAir)) for (up in listOf(true, false)) {
            var e = -12.0
            var prev = SkyTint.tone(e, up, base)
            while (e < 70) {
                e += 0.25
                val t = SkyTint.tone(e, up, base)
                val a = prev?.bar ?: base.surface; val b = t?.bar ?: base.surface
                assertTrue("jump at $e: ${dist(a, b)}", dist(a, b) < 0.02f)
                prev = t
            }
        }
    }

    @Test fun textStaysReadableOnTheTintedBarAndGroundInEverySkin() {
        for (skin in Skin.entries.filter { it != Skin.BLACK }) for (dark in listOf(false, true)) for (up in listOf(true, false)) {
            val c = airColors(dark, skin)
            var e = -10.0
            while (e <= 70) {
                val t = SkyTint.tone(e, up, c)
                if (t != null) {
                    val tag = "$skin dark=$dark up=$up e=$e"
                    for (g in listOf(t.bar, t.ground)) {
                        assertTrue("$tag text ${ratio(c.text, g)}", ratio(c.text, g) >= 7.0)
                        assertTrue("$tag text2 ${ratio(c.text2, g)}", ratio(c.text2, g) >= 4.5)
                    }
                    assertTrue("$tag accent on ground ${ratio(c.accent, t.ground)}", ratio(c.accent, t.ground) >= 4.5)
                }
                e += 0.5
            }
        }
    }

    // ---------------------------------------------------------------- moving rain

    @Test fun rainFallsAndStartsOverAtTheTop() {
        val drops = SkyRain.drops(36)
        for (d in drops) {
            assertEquals("the still frame is where it was", d.y0, SkyRain.at(d, 0f), 1e-6f)
            assertTrue(SkyRain.at(d, 0.05f) > d.y0 || SkyRain.at(d, 0.05f) < 0.1f) // moved down, or wrapped to the top
            for (t in listOf(0.3f, 1.7f, 9f, 120f)) { val y = SkyRain.at(d, t); assertTrue(y >= 0f && y < 1.2f) }
        }
        // faster drops fall further in the same time (before any wraps)
        val (slow, fast) = drops.minBy { it.speed } to drops.maxBy { it.speed }
        assertTrue(fast.speed * SkyRain.FALL * 0.1f > slow.speed * SkyRain.FALL * 0.1f)
    }

    // ---------------------------------------------------------------- liquid rings

    @Test fun theLevelHoldsTheGoalsShareOfTheVessel() {
        assertEquals(0f, LiquidRing.area(-1f), 1e-6f)
        assertEquals(0.5f, LiquidRing.area(0f), 1e-6f)
        assertEquals(1f, LiquidRing.area(1f), 1e-6f)
        assertEquals(-1f, LiquidRing.level(0f), 0f)
        assertEquals(1f, LiquidRing.level(1f), 0f)
        assertEquals(0f, LiquidRing.level(0.5f), 1e-5f)
        for (k in 1..99) {
            val f = k / 100f
            assertEquals("fill $f", f, LiquidRing.area(LiquidRing.level(f)), 1e-4f)
        }
        // a quarter full sits well below the middle; the round bottom makes it less than half way down
        assertTrue(LiquidRing.level(0.25f) < -0.35f && LiquidRing.level(0.25f) > -0.5f)
    }

    @Test fun overTheGoalIsFullAndNoReadingIsNoLiquid() {
        assertEquals(1f, LiquidRing.fill(14_000.0, 10_000.0)!!, 0f)
        assertEquals(0.5f, LiquidRing.fill(5_000.0, 10_000.0)!!, 1e-6f)
        assertNull(LiquidRing.fill(null, 10_000.0))
        assertNull(LiquidRing.fill(500.0, 0.0))
        assertEquals(0f, LiquidRing.fill(0.0, 30.0)!!, 0f)
    }

    @Test fun theSurfaceTiltsAgainstGravity() {
        assertEquals(0f, LiquidRing.tilt(0f, 9.81f, 0f), 1e-6f)
        assertEquals((PI / 2).toFloat(), LiquidRing.tilt(9.81f, 0f, 0f), 1e-5f)
        assertEquals((-PI / 4).toFloat(), LiquidRing.tilt(-5f, 5f, 0f), 1e-5f)
        // lying flat on a table: no gravity in the screen, the last tilt holds
        assertEquals(0.3f, LiquidRing.tilt(0.2f, 0.4f, 0.3f), 0f)
    }

    @Test fun theSpringSloshesPastLevelAndSettles() {
        val s = Slosh()
        val target = 0.5f
        var peak = 0f
        var t = 0f
        while (t < 6f) { s.step(1 / 60f, target); peak = max(peak, s.angle); t += 1 / 60f }
        assertTrue("overshoots (a slosh): $peak", peak > target * 1.15f)
        assertEquals("settles", target, s.angle, 0.01f)
        assertTrue("the wave dies away: ${s.wave}", s.wave < 0.01f)
    }

    @Test fun aSwingOrAShakeRaisesAWaveThatDiesAway() {
        val s = Slosh()
        s.step(1 / 60f, 1.0f)
        repeat(10) { s.step(1 / 60f, 1.0f) }
        assertTrue("a fast turn raises a wave: ${s.wave}", s.wave > 0.02f)
        val calm = Slosh()
        repeat(30) { calm.step(1 / 60f, 0f, push = 25f) }
        assertTrue("a shake raises a wave: ${calm.wave}", calm.wave > 0.05f)
        repeat(600) { calm.step(1 / 60f, 0f) }
        assertTrue("it dies away: ${calm.wave}", calm.wave < 0.005f)
        // a violent shake never throws the wave out of the vessel
        val wild = Slosh()
        repeat(300) { wild.step(1 / 60f, if (it % 2 == 0) 3f else -3f, push = 200f) }
        assertTrue(wild.wave <= Slosh.MAX_WAVE)
    }

    @Test fun theSpringStaysStableAndTakesTheShortWayRound() {
        val s = Slosh()
        s.snap(3.0f)
        // from just short of half a turn to just past it: through the bottom (+), not back across the top
        s.step(1 / 60f, -3.0f)
        assertTrue("short way: ${s.vel}", s.vel > 0f)
        // a long pause (the app was away) is one clamped step, never a blow-up
        val p = Slosh()
        repeat(20) { p.step(5f, 1.2f, push = 50f) }
        assertTrue(p.angle.isFinite() && p.wave.isFinite())
        assertTrue(abs(p.angle) <= PI.toFloat())
    }

    @Test fun theSurfacesWavesCancelOutAcrossTheVessel() {
        // so the wave moves liquid from side to side without adding or taking any
        for (ph in listOf(0f, 0.7f, 2.1f, 4f)) {
            var sum = 0f
            val n = 400
            for (k in 0..n) sum += Slosh.surface(-1f + 2f * k / n, 0.2f, ph)
            assertEquals(0f, sum / (n + 1), 1e-3f)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun dist(a: Color, b: Color): Float = max(abs(a.red - b.red), max(abs(a.green - b.green), abs(a.blue - b.blue)))

    @Test fun aPlaceIsNeededForTheTint() {
        // no fix and no band spot: no tint (Sky follows the phone's dark theme)
        val s = CS.ui.copy(lat = null, lon = null, trail = CS.ui.trail.copy(bandSpot = null))
        assertNull(SkyTint.now(s, Sample.now.toEpochMilli(), LightAir))
        assertNotNull(SkyTint.now(CS.ui.copy(lat = 46.5, lon = 9.5), Sun.times(LocalDate.of(2026, 12, 6), 46.5, 9.5, ZoneOffset.UTC)!!.first + 20 * 60_000, LightAir))
    }
}
