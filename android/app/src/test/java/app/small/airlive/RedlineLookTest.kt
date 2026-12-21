package app.small.airlive

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/** 5.0 REDLINE: the palette's contrast (WCAG AA), the stored look, the capitals rule and the board's pace sums. */
class RedlineLookTest {
    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private val c = RedlineAir
    private val grounds = listOf("bg" to c.bg, "surface" to c.surface, "surface2" to c.surface2, "twill" to Rl.TWILL)

    @Test fun everyTextAndGroundPairIsAa() {
        for ((g, ground) in grounds) {
            assertTrue("text on $g ${ratio(c.text, ground)}", ratio(c.text, ground) >= 7.0)
            // body text 4.5:1 (AA); labels are 14 sp bold and up, held to the same 4.5
            for ((n, fg) in listOf("text2" to c.text2, "accent" to c.accent, "good" to c.good, "watch" to c.watch, "low" to c.low,
                    "series" to c.series, "seriesPrev" to c.seriesPrev, "RED_TEXT" to Rl.RED_TEXT)) {
                assertTrue("$n on $g ${ratio(fg, ground)}", ratio(fg, ground) >= 4.5)
            }
            // graphics (lines, dots, the live red, outlines) 3:1
            for ((n, fg) in listOf("live" to c.live, "outline" to c.outline, "RED" to Rl.RED)) {
                assertTrue("$n on $g ${ratio(fg, ground)}", ratio(fg, ground) >= 3.0)
            }
        }
        // words on their own containers: buttons, pills, plates
        assertTrue(ratio(c.onAccent, c.accent) >= 7.0)
        assertTrue(ratio(c.onAccentC, c.accentC) >= 4.5)
        assertTrue(ratio(c.good, c.goodC) >= 4.5)
        assertTrue(ratio(c.watch, c.watchC) >= 4.5)
        assertTrue(ratio(c.low, c.lowC) >= 4.5)
        for (g in listOf(c.accentC, c.goodC, c.watchC, c.lowC, c.usualBand)) assertTrue("text2 on a tint ${ratio(c.text2, g)}", ratio(c.text2, g) >= 4.5)
        // the pit boards and plates: carbon on yellow and bone, bone on the engaged tab's red, grey on panel 2
        assertTrue(ratio(Rl.CARBON, Rl.YELLOW) >= 7.0)
        assertTrue(ratio(Rl.CARBON, Rl.BONE) >= 7.0)
        assertTrue("bone on the red plate ${ratio(Rl.BONE, Rl.RED_PLATE)}", ratio(Rl.BONE, Rl.RED_PLATE) >= 4.5)
        assertTrue(ratio(Rl.GREY, Rl.PANEL2) >= 4.5)
        // the dimmed last reading is a giant numeral: large text, 3:1
        assertTrue(ratio(Rl.DIM, Rl.CARBON) >= 3.0)
        assertTrue(c.dark)
    }

    @Test fun zonesReadOnEveryGround() {
        for ((g, ground) in grounds) for (i in 0 until 5) assertTrue("zone ${i + 1} on $g ${ratio(c.z[i], ground)}", ratio(c.z[i], ground) >= 3.0)
        // the lit shift lights and rev segments against their own dark states
        assertTrue(ratio(Rl.BONE, Rl.OFF_A) >= 3.0)
        assertTrue(ratio(Rl.YELLOW, Rl.OFF_B) >= 3.0)
        assertTrue(ratio(Rl.BONE, Rl.ASPHALT) >= 3.0)
        // sleep stages on the cards
        for (st in listOf(c.deep, c.core, c.rem, c.awake)) assertTrue(ratio(st, c.surface) >= 3.0)
    }

    @Test fun theLookIsStoredAndDefaultsToRedline() {
        assertEquals(AirLook.REDLINE, AppSettings().look)
        // a 4.15 settings line (no look in it) reads as REDLINE
        val old = AppSettings(appearance = Appearance.DARK, skin = Skin.BLACK).line().substringBeforeLast(',')
        assertEquals(AirLook.REDLINE, AppSettings.parse(old).look)
        assertEquals(Skin.BLACK, AppSettings.parse(old).skin)
        // 6.0 P-51: a saved Clear choice opens as REDLINE, and Clear can no longer be set
        val clear = AppSettings(look = AirLook.CLEAR)
        assertEquals(AirLook.REDLINE, AppSettings.parse(clear.line()).look)
        assertEquals(AirLook.REDLINE, AppSettings().with(SettingCmd.SetLook(AirLook.CLEAR)).look)
        assertEquals(AirLook.REDLINE, AirLook.of("nonsense"))
    }

    @Test fun capitalsOnlyForLabelsAndTitles() {
        assertTrue(Caps.on(RlType.label))
        assertTrue(Caps.on(RlType.titleL))
        assertTrue(Caps.on(RlType.nav))
        assertFalse(Caps.on(RlType.body))
        assertFalse(Caps.on(RlType.unit))
        assertFalse(Caps.on(RlType.numL))
        assertFalse(Caps.on(ClearType.label))
        assertFalse(Caps.on(TextStyle()))
    }

    @Test fun theTokensFollowTheLook() {
        try {
            LookNow.look = AirLook.CLEAR
            assertEquals(ClearType.body, AirType.body)
            LookNow.look = AirLook.REDLINE
            assertEquals(RlType.body, AirType.body)
            assertEquals(16f, AirType.body.fontSize.value)
            assertTrue(AirType.label.fontSize.value >= 14f)
        } finally { LookNow.look = AirLook.CLEAR }
    }

    // ---------------------------------------------------------------- the board's pace sums

    /** 10,000 by midnight at a flat 500 an hour from 08:00 (hours 8..23 = 16 x 500 = 8,000); 2,600 by 09:xx. */
    private fun fc(soFar: Int, projected: Int, nowH: Int): Forecast {
        var c = 0
        val proj = (0 until 24).map { h -> c += if (h >= 8) 500 else 0; c }
        return Forecast(soFar, projected, 10_000, 0, List(nowH + 1) { 0 }, proj, 20)
    }

    @Test fun goalByReadsTheForecastHourByHour() {
        // 14:30, 5,250 so far, the rest of this hour adds 250, then 500 an hour: 5,500 by 15:00, 10,000 by 24:00
        val f = fc(5_250, 5_250 + 250 + 9 * 500, 14)
        assertEquals(24, RlPace.goalBy(f, 10_000))
        assertEquals(17, RlPace.goalBy(f, 6_500))
        assertEquals(15, RlPace.goalBy(f, 5_500))
        // already there, or short by midnight: no time
        assertNull(RlPace.goalBy(f, 5_000))
        assertNull(RlPace.goalBy(f, 12_000))
        assertNull(RlPace.goalBy(f.copy(actual = emptyList()), 6_000))
    }

    @Test fun crossedAtIsTheBlockThatPassedTheGoal() {
        val bins = List(144) { if (it in 48..53) 300 else 0 }
        assertEquals(52 * 10, RlPace.crossedAt(bins, 1_000))
        assertEquals(49 * 10, RlPace.crossedAt(bins, 300))
        assertNull(RlPace.crossedAt(bins, 2_000))
        assertEquals("−1,234", RlPace.gap(1_234.0))
        assertEquals("−1.5", RlPace.gap(1.5, 1))
    }
}
