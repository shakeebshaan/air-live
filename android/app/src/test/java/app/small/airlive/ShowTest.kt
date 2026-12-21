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
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 4.2 Show hub: settings, skins (G20), sky (G15), lite when slow (G20), zone shift, buzz language (G18), feel (G22), tone (G23), scale steps (G16). */
class ShowTest {

    // ---------------------------------------------------------------- settings

    @Test fun settingsRoundTripKeepsEveryField() {
        val st = AppSettings(Appearance.SKY, sounds = true, heartSound = true, haptics = false, skin = Skin.ICE, liteWhenSlow = false,
            rolling = true, buzzLang = true, feelChart = true, hearChart = true, showMotion = true, showSound = true, moments = true)
        assertEquals(st, AppSettings.parse(st.line()))
    }

    @Test fun anOlderFourFieldLineGetsTheNewDefaults() {
        val st = AppSettings.parse("DARK,1,0,1")
        assertEquals(Appearance.DARK, st.appearance)
        assertTrue(st.sounds)
        assertEquals(Skin.CLEAR, st.skin)
        assertTrue("lite when slow is on by default", st.liteWhenSlow)
        assertFalse(st.rolling || st.buzzLang || st.feelChart || st.hearChart || st.showMotion || st.showSound || st.moments)
    }

    @Test fun showSwitchesAreOffByDefault() {
        val st = AppSettings()
        assertFalse(st.showMotion); assertFalse(st.showSound); assertFalse(st.moments)
        assertEquals(Skin.CLEAR, st.skin)
    }

    @Test fun commandsChangeOnlyTheirOwnField() {
        val st = AppSettings()
        assertEquals(st.copy(skin = Skin.NEON), st.with(SettingCmd.SetSkin(Skin.NEON)))
        assertEquals(st.copy(moments = true), st.with(SettingCmd.Moments(true)))
        assertEquals(st.copy(feelChart = true), st.with(SettingCmd.FeelChart(true)))
        assertEquals(st, st.with(SettingCmd.TryBuzz(BuzzKind.GOAL)))
        // turning sounds off still turns the heartbeat sound off with it
        assertFalse(st.copy(sounds = true, heartSound = true).with(SettingCmd.Sounds(false)).heartSound)
    }

    @Test fun blackSaverIsAlwaysDarkAndSkyFollowsTheSun() {
        assertTrue(AppSettings(appearance = Appearance.LIGHT, skin = Skin.BLACK).isDark(false, null))
        val sky = AppSettings(appearance = Appearance.SKY)
        assertFalse(sky.isDark(true, SkyPhase.DAY))
        assertFalse(sky.isDark(true, SkyPhase.DAWN))
        assertTrue(sky.isDark(false, SkyPhase.NIGHT))
        assertTrue(sky.isDark(false, SkyPhase.DUSK))
        // no place known yet: the phone's own theme
        assertTrue(sky.isDark(true, null)); assertFalse(sky.isDark(false, null))
    }

    // ---------------------------------------------------------------- G20 skins: contrast in every skin, light and dark

    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    @Test fun everySkinKeepsTextAndAccentReadable() {
        for (skin in Skin.entries) for (dark in listOf(false, true)) for (sky in listOf(null, SkyPhase.DAWN, SkyPhase.DUSK)) {
            val c = airColors(dark || skin == Skin.BLACK, skin, sky)
            val tag = "$skin dark=$dark sky=$sky"
            for (g in listOf(c.bg, c.surface, c.surface2)) {
                assertTrue("$tag text", ratio(c.text, g) >= 7.0)
                assertTrue("$tag text2 ${ratio(c.text2, g)}", ratio(c.text2, g) >= 4.5)
            }
            assertTrue("$tag accent on surface ${ratio(c.accent, c.surface)}", ratio(c.accent, c.surface) >= 4.5)
            assertTrue("$tag accent on bg ${ratio(c.accent, c.bg)}", ratio(c.accent, c.bg) >= 4.5)
            assertTrue("$tag on accent ${ratio(c.onAccent, c.accent)}", ratio(c.onAccent, c.accent) >= 4.5)
            assertTrue("$tag on accent container ${ratio(c.onAccentC, c.accentC)}", ratio(c.onAccentC, c.accentC) >= 4.5)
            assertTrue("$tag live line ${ratio(c.live, c.surface)}", ratio(c.live, c.surface) >= 3.0)
        }
    }

    /** PRO LOOK: a skin changes emphasis, never the palette: every colour it uses is already one of CLEAR's. */
    @Test fun skinsUseOnlyClearColours() {
        fun all(c: AirColors) = listOf(c.bg, c.surface, c.surface2, c.scrim, c.text, c.text2, c.accent, c.onAccent, c.accentC, c.onAccentC,
            c.outline, c.divider, c.grid, c.usualBand, c.good, c.goodC, c.watch, c.watchC, c.low, c.lowC, c.deep, c.core, c.rem, c.awake,
            c.series, c.seriesPrev, c.live) + c.z
        for (dark in listOf(false, true)) {
            val clear = all(if (dark) DarkAir else LightAir).toSet()
            for (skin in listOf(Skin.NEON, Skin.BLOOD, Skin.ICE)) {
                val extra = all(airColors(dark, skin)).filter { it !in clear }
                assertTrue("$skin dark=$dark adds $extra", extra.isEmpty())
            }
        }
        // the sky picks light or dark only: no tint
        assertEquals(DarkAir, airColors(true, Skin.CLEAR, SkyPhase.DUSK))
        assertEquals(LightAir, airColors(false, Skin.CLEAR, SkyPhase.DAWN))
    }

    @Test fun skinsKeepTheZoneAndSleepColours() {
        for (skin in listOf(Skin.NEON, Skin.BLOOD, Skin.ICE)) {
            assertEquals(LightAir.z, airColors(false, skin).z)
            assertEquals(DarkAir.deep, airColors(true, skin).deep)
            assertEquals(DarkAir.good, airColors(true, skin).good)
        }
        assertEquals(Color.Black, airColors(true, Skin.BLACK).bg)
        assertTrue(airColors(false, Skin.BLACK).dark)
        assertEquals(LightAir, airColors(false, Skin.CLEAR))
    }

    // ---------------------------------------------------------------- G15 sky

    private val utc: ZoneId = ZoneOffset.UTC

    @Test fun skyPhaseFollowsSunriseAndSunset() {
        // a made-up place on the equator at 0° longitude: sunrise and sunset about 06:00 and 18:00 UTC
        val day = LocalDate.of(2030, 3, 20)
        fun at(h: Int, m: Int = 0) = day.atTime(h, m).atZone(utc).toInstant().toEpochMilli()
        assertEquals(SkyPhase.DAY, SkyNow.phase(at(12), 0.0, 0.0, utc))
        assertEquals(SkyPhase.NIGHT, SkyNow.phase(at(1), 0.0, 0.0, utc))
        assertEquals(SkyPhase.NIGHT, SkyNow.phase(at(22), 0.0, 0.0, utc))
        assertEquals(SkyPhase.DAWN, SkyNow.phase(at(6, 5), 0.0, 0.0, utc))
        assertEquals(SkyPhase.DUSK, SkyNow.phase(at(18, 10), 0.0, 0.0, utc))
    }

    @Test fun polarNightHasNoPhase() {
        val t = LocalDate.of(2030, 12, 21).atTime(12, 0).atZone(utc).toInstant().toEpochMilli()
        assertNull(SkyNow.phase(t, 85.0, 0.0, utc))
    }

    @Test fun rainShowsOnlyWhileTheReadingIsFreshAndWet() {
        val now = 10_000_000L
        assertTrue(SkyNow.raining(Wx(now - 60_000, 20.0, null, null, null, null, rain = 0.4), now))
        assertFalse(SkyNow.raining(Wx(now - 60_000, 20.0, null, null, null, null, rain = 0.0), now))
        assertFalse(SkyNow.raining(Wx(now - 3 * 3_600_000L, 20.0, null, null, null, null, rain = 3.0), now))
        assertFalse(SkyNow.raining(Wx(now, 20.0, null, null, null, null), now))
        assertFalse(SkyNow.raining(null, now))
    }

    @Test fun weatherReadsTheRainAndOldLinesStillParse() {
        val f = """{"current":{"temperature_2m":18.5,"relative_humidity_2m":90,"uv_index":0.2,"precipitation":1.6},"daily":{"temperature_2m_max":[21.0]}}"""
        assertEquals(1.6, Weather.parse(5L, f, null)!!.rain!!, 1e-9)
        assertTrue(Weather.url(1.0, 2.0).contains("precipitation"))
        val old = Wx.parse("5,18.5,90,0.2,,21.0")!!
        assertNull(old.rain)
        val w = Wx(5L, 18.5, 90.0, 0.2, null, 21.0, 1.6)
        assertEquals(w, Wx.parse(w.line()))
    }

    // ---------------------------------------------------------------- G20 lite when slow

    @Test fun smoothFramesNeverTripTheWatch() {
        val w = SlowWatch()
        repeat(600) { assertFalse(w.frame(16_600_000L, 60f)) }
    }

    @Test fun manySlowFramesTripItAndResetStartsOver() {
        val w = SlowWatch(window = 120, share = 0.25)
        var tripped = false
        repeat(120) { i -> tripped = w.frame(if (i % 3 == 0) 40_000_000L else 16_000_000L, 60f) }
        assertTrue("a third of the frames over 25 ms at 60 Hz", tripped)
        w.reset()
        assertFalse(w.frame(40_000_000L, 60f))
    }

    @Test fun aFewSlowFramesOrAPauseDoNotTripIt() {
        val w = SlowWatch(window = 120, share = 0.25)
        var tripped = false
        repeat(240) { i -> tripped = tripped || w.frame(if (i % 10 == 0) 40_000_000L else 8_000_000L, 120f) }
        assertFalse(tripped)
        assertFalse("a 2 s pause is not a frame", w.frame(2_000_000_000L, 60f))
    }

    @Test fun liteTripsOnlyWhenAllowed() {
        Lite.reset()
        repeat(200) { Lite.frame(50_000_000L, 60f, enabled = false) }
        assertFalse(Lite.slow)
        repeat(200) { Lite.frame(50_000_000L, 60f, enabled = true) }
        assertTrue(Lite.slow)
        Lite.reset()
        assertFalse(Lite.slow)
    }

    // ---------------------------------------------------------------- zone shift

    @Test fun aZoneChangeCountsOnlyOnceHeld() {
        val z = ZoneShift(holdS = 15)
        assertNull(z.feed(0, 2)) // the first reading sets the zone
        assertNull(z.feed(1, 3))
        for (t in 2L..15L) assertNull(z.feed(t, 3))
        assertEquals(3, z.feed(16, 3))
        assertEquals(3, z.zone)
    }

    @Test fun aFlickerAcrossABoundaryMakesNoChange() {
        val z = ZoneShift(holdS = 15)
        z.feed(0, 2)
        for (t in 1L..60L) assertNull(z.feed(t, if (t % 4 == 0L) 3 else 2))
        assertEquals(2, z.zone)
    }

    @Test fun noReadingStartsTheHoldAgain() {
        val z = ZoneShift(holdS = 15)
        z.feed(0, 1)
        for (t in 1L..10L) z.feed(t, 2)
        z.feed(11, null)
        for (t in 12L..20L) assertNull(z.feed(t, 2))
        assertEquals(2, z.feed(27, 2))
    }

    // ---------------------------------------------------------------- G18 buzz language

    @Test fun eachPatternHasItsStrengthsAndTheyDiffer() {
        for (k in BuzzKind.entries) {
            val p = BuzzLang.pattern(k)
            BuzzLang.amps(k)?.let { assertEquals("$k", p.size, it.size) }
            assertTrue(p.sum() in 200..1200)
        }
        val up = BuzzLang.amps(BuzzKind.ZONE_UP)!!.filter { it > 0 }
        val down = BuzzLang.amps(BuzzKind.ZONE_DOWN)!!.filter { it > 0 }
        assertEquals(up.sorted(), up)
        assertEquals(down.sortedDescending(), down)
        assertEquals(BuzzLang.pattern(BuzzKind.ALERT).toList(), Buzz.HEART.toList())
        assertEquals(4, BuzzKind.entries.map { BuzzLang.pattern(it).toList() }.distinct().size)
    }

    @Test fun momentsMapToTheirBuzz() {
        assertEquals(BuzzKind.ZONE_UP, BuzzLang.kindOf(MomentKind.TOP_ZONE))
        assertEquals(BuzzKind.ZONE_DOWN, BuzzLang.kindOf(MomentKind.REST))
        assertEquals(BuzzKind.GOAL, BuzzLang.kindOf(MomentKind.RECORD))
    }

    // ---------------------------------------------------------------- G22 feel

    @Test fun strengthRisesWithTheValueAndIsAlwaysFelt() {
        assertEquals(0f, ChartFeel.frac(50.0, 50.0, 150.0), 1e-6f)
        assertEquals(1f, ChartFeel.frac(200.0, 50.0, 150.0), 1e-6f)
        assertEquals(0.5f, ChartFeel.frac(7.0, 7.0, 7.0), 1e-6f)
        var last = 0
        for (i in 0..10) {
            val a = ChartFeel.amp(i / 10f)
            assertTrue(a >= last); last = a
        }
        assertEquals(40, ChartFeel.amp(0f))
        assertEquals(255, ChartFeel.amp(1f))
    }

    // ---------------------------------------------------------------- G23 hear

    @Test fun pitchRunsTwoOctavesAndBack() {
        assertEquals(220.0, ChartTone.freq(0f), 1e-9)
        assertEquals(440.0, ChartTone.freq(0.5f), 1e-9)
        assertEquals(880.0, ChartTone.freq(1f), 1e-9)
        assertEquals(0.3f, ChartTone.fracOf(ChartTone.freq(0.3f)), 1e-5f)
    }

    private fun rms(a: ShortArray, from: Int, to: Int): Double {
        var s = 0.0
        for (i in from until to) s += a[i].toDouble() * a[i]
        return sqrt(s / (to - from))
    }

    @Test fun theToneLastsItsTimeAndAGapIsSilent() {
        val v = listOf(60.0, 80.0, null, null, 100.0, 70.0)
        val pcm = ChartTone.pcm(v, seconds = 3.0)
        assertEquals((Sonic.RATE * 3.0).toInt(), pcm.size)
        val per = pcm.size / v.size
        // the middle of the gap is quiet; a value slot is not
        assertTrue(rms(pcm, (2.4 * per).toInt(), (3.6 * per).toInt()) < 200)
        assertTrue(rms(pcm, (0.3 * per).toInt(), (0.7 * per).toInt()) > 2000)
        assertTrue(pcm.all { abs(it.toInt()) < Short.MAX_VALUE })
    }

    @Test fun anEmptyChartMakesNoSound() {
        assertEquals(0, ChartTone.pcm(listOf(null, null)).size)
        assertEquals(0, ChartTone.pcm(emptyList()).size)
    }

    @Test fun theToneIsTheSameEveryTime() {
        val v = listOf(1.0, 3.0, 2.0)
        assertTrue(ChartTone.pcm(v).contentEquals(ChartTone.pcm(v)))
    }

    // ---------------------------------------------------------------- G16 one chart, every scale

    private val z: ZoneId = ZoneOffset.UTC
    private val now = LocalDate.of(2030, 3, 20).atTime(15, 0).atZone(z).toInstant().toEpochMilli()

    @Test fun pinchingOutStepsThroughEveryRange() {
        var p = HrPick(HrRange.LIVE)
        val seen = mutableListOf(p.range)
        while (true) { p = HrScale.out(p, now - 60_000, now, z) ?: break; seen += p.range }
        assertEquals(listOf(HrRange.LIVE, HrRange.H1, HrRange.H6, HrRange.DAY, HrRange.D3, HrRange.D5, HrRange.D7, HrRange.D30), seen)
    }

    @Test fun theStepHoldsTheMomentUnderTheFingers() {
        // pinching out from a day 9 days ago lands on the 7-day window that holds it (back 1)
        val nineDaysAgo = now - 9 * 86_400_000L
        assertEquals(HrPick(HrRange.D3, 3), HrScale.out(HrPick(HrRange.DAY, 9), nineDaysAgo, now, z))
        assertEquals(HrPick(HrRange.D7, 1), HrScale.holding(HrRange.D7, nineDaysAgo, now, z))
        val back = HrRanges.window(HrScale.holding(HrRange.D7, nineDaysAgo, now, z), now, z)
        assertTrue(nineDaysAgo in back.fromMs until back.toMs)
        // 6 h out of the last hour
        assertEquals(HrPick(HrRange.H6, 0), HrScale.out(HrPick(HrRange.H1), now - 30 * 60_000, now, z))
    }

    @Test fun pinchingIntoOneDayOfManyOpensThatDay() {
        val fourDaysAgo = now - 4 * 86_400_000L
        assertEquals(HrPick(HrRange.DAY, 4), HrScale.into(HrPick(HrRange.D30), fourDaysAgo, now, z))
        assertNull("a day or less has nothing to step into", HrScale.into(HrPick(HrRange.DAY), now, now, z))
        assertNull("30 days is the widest", HrScale.out(HrPick(HrRange.D30), now, now, z))
        assertNotNull("a custom range steps out to 30 days", HrScale.out(HrPick(HrRange.CUSTOM), now, now, z))
    }
}
