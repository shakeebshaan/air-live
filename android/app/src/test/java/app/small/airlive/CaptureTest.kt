package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.cos
import kotlin.math.sqrt

/** 4.14b fork D: X8's hex grid, claims and territory, on a made-up spot (lat 0.5, lon 0.5) and near the poles. */
class CaptureTest {
    private val zone = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 6, 3) // a Wednesday
    private fun ms(d: LocalDate, h: Int = 9): Long = d.atTime(h, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** Metres between two points (equirectangular: fine at these distances). */
    private fun metres(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val dy = Math.toRadians(b.first - a.first) * HexGrid.EARTH_M
        val dx = Math.toRadians(HexGrid.lon180(b.second - a.second)) * HexGrid.EARTH_M * cos(Math.toRadians((a.first + b.first) / 2))
        return sqrt(dx * dx + dy * dy)
    }

    // ------------------------------------------------------------ the grid

    @Test fun aHexsCentreFallsInTheSameHex() {
        val h = HexGrid.of(0.5, 0.5)
        assertEquals(0, h.band)
        val c = HexGrid.centre(h)
        assertEquals(h, HexGrid.of(c.first, c.second))
        assertTrue(metres(c, 0.5 to 0.5) <= HexGrid.SIZE_M + 1e-6) // within a corner's reach
        assertEquals(h, Hex.parse(h.key))
    }

    @Test fun neighboursAreAbout100MetresApart() {
        val h = HexGrid.of(0.5, 0.5)
        val c = HexGrid.centre(h)
        for ((dq, dr) in listOf(1 to 0, 0 to 1, -1 to 1, -1 to 0, 0 to -1, 1 to -1)) {
            val n = HexGrid.centre(Hex(h.band, h.q + dq, h.r + dr))
            assertEquals(100.0, metres(c, n), 0.5)
        }
        // corners are 57.7 m from the centre, six of them, and the area is about 8,660 m²
        val k = HexGrid.corners(h)
        assertEquals(6, k.size)
        for (p in k) assertEquals(HexGrid.SIZE_M, metres(c, p), 0.5)
        assertEquals(8660.0, HexGrid.AREA_M2, 1.0)
    }

    @Test fun aWalkOf500MetresCrossesAboutFiveHexes() {
        // due east at lat 0.5: a point every 10 m
        val step = 10.0 / (HexGrid.EARTH_M * cos(Math.toRadians(0.5))) * 180 / Math.PI
        val keys = (0..50).map { HexGrid.of(0.5, 0.5 + it * step).key }.toSet()
        assertTrue("${keys.size}", keys.size in 5..7)
    }

    @Test fun nearThePolesItStillWorks() {
        for (lat in listOf(89.9999, 90.0, 95.0, -89.9999, -90.0)) {
            val h = HexGrid.of(lat, 0.5)
            val c = HexGrid.centre(h)
            assertTrue("$lat -> ${c.first}", c.first in -90.0..90.0)
            assertTrue(c.first.isFinite() && c.second.isFinite())
            assertEquals(h, HexGrid.of(c.first, c.second))
        }
        assertEquals(89, HexGrid.band(90.0))
        assertEquals(-90, HexGrid.band(-90.0))
        // hexes stay about 100 m apart at 89.5 degrees north too
        val h = HexGrid.of(89.5, 10.0)
        assertEquals(100.0, metres(HexGrid.centre(h), HexGrid.centre(Hex(h.band, h.q + 1, h.r))), 1.0)
    }

    @Test fun longitudeFoldsAt180() {
        assertEquals(-179.5, HexGrid.lon180(180.5), 1e-9)
        assertEquals(179.5, HexGrid.lon180(-180.5), 1e-9)
        assertEquals(HexGrid.of(0.5, -179.5), HexGrid.of(0.5, 180.5))
        assertEquals(0.5, HexGrid.lon180(360.5), 1e-9)
    }

    @Test fun rowsRestartAtEachWholeDegree() {
        val a = HexGrid.of(0.9999, 0.5)
        val b = HexGrid.of(1.0001, 0.5)
        assertEquals(0, a.band)
        assertEquals(1, b.band)
        assertNotEquals(a.key, b.key)
    }

    @Test fun badKeysAreNotHexes() {
        assertNull(Hex.parse("0:1"))
        assertNull(Hex.parse("a:b:c"))
        assertNull(Claim.parse("0:1:2,x,2,3"))
        assertNull(Claim.parse("nope,1,2,3"))
    }

    // ------------------------------------------------------------ claims

    @Test fun onlyFixesInTheFatBurnBandWithAGoodFixClaim() {
        val t = ms(today)
        val pts = listOf(
            Pt(t, 0.5, 0.5, bpm = 112),
            Pt(t + 10_000, 0.5, 0.5, bpm = 115), // same hex again
            Pt(t + 20_000, 0.5, 0.5015, bpm = 140), // over the band
            Pt(t + 30_000, 0.5, 0.503, bpm = null), // no heart rate: never guessed
            Pt(t + 40_000, 0.5, 0.5045, acc = 80f, bpm = 112), // a poor fix
            Pt(t + 50_000, 0.5, 0.506, bpm = 120),
        )
        val c = Capture.claims(pts, 111, 130)
        assertEquals(2, c.size)
        val first = c.getValue(HexGrid.of(0.5, 0.5).key)
        assertEquals(t, first.first)
        assertEquals(t + 10_000, first.last)
        assertEquals(2, first.fixes)
        assertTrue(HexGrid.of(0.5, 0.506).key in c)
        assertFalse(Capture.inBand(Pt(t, 0.5, 0.5, bpm = 110), 111, 130))
        assertTrue(Capture.inBand(Pt(t, 0.5, 0.5, bpm = 130), 111, 130))
    }

    @Test fun mergeKeepsTheFirstClaimAndAddsFixes() {
        val a = mapOf("0:1:2" to Claim("0:1:2", 100, 200, 3))
        val b = mapOf("0:1:2" to Claim("0:1:2", 50, 150, 2), "0:3:4" to Claim("0:3:4", 300, 300, 1))
        val m = Capture.merge(a, b)
        assertEquals(Claim("0:1:2", 50, 200, 5), m["0:1:2"])
        assertEquals(2, m.size)
        assertEquals(m, Capture.parse(Capture.format(m)))
        assertEquals(setOf(1L, 22L), Capture.parseScanned(Capture.formatScanned(setOf(22L, 1L)) + "junk\n"))
    }

    @Test fun territoryCountsWeeksFromMonday() {
        val claims = listOf(
            Claim("0:0:0", ms(today), ms(today), 1), // this week (Wednesday)
            Claim("0:0:1", ms(today.minusDays(2)), ms(today), 4), // Monday: this week
            Claim("0:0:2", ms(today.minusDays(3)), ms(today.minusDays(3)), 1), // Sunday: last week
            Claim("0:0:3", ms(today.minusWeeks(3)), ms(today.minusWeeks(3)), 2),
            Claim("0:0:4", ms(today.minusWeeks(3)), ms(today.minusWeeks(3)), 1),
            Claim("0:0:5", ms(today.minusWeeks(3)), ms(today.minusWeeks(3)), 1),
            Claim("0:0:6", ms(today.minusWeeks(20)), ms(today.minusWeeks(20)), 1), // older than the chart
        )
        val t = Capture.territory(claims, today, zone)
        assertEquals(7, t.total)
        assertEquals(2, t.thisWeek)
        assertEquals(Capture.WEEKS, t.weeks.size)
        assertEquals(LocalDate.of(2026, 6, 1), t.weeks.last().first)
        assertEquals(2, t.weeks.last().second)
        assertEquals(1, t.weeks[Capture.WEEKS - 2].second)
        assertEquals(3, t.weeks[Capture.WEEKS - 4].second)
        assertEquals(LocalDate.of(2026, 5, 11) to 3, t.best)
        assertEquals(today.minusWeeks(20), t.first)
        assertEquals(7 * HexGrid.AREA_M2 / 10_000, t.areaHa, 1e-9)
        assertEquals("7 hexes claimed · 2 new this week", Capture.line(t))
        assertEquals("1 hex claimed · 0 new this week", Capture.line(Capture.territory(listOf(claims.last()), today, zone)))
        val none = Capture.territory(emptyList(), today, zone)
        assertNull(Capture.line(none))
        assertNull(none.best)
        assertNull(none.first)
    }

    @Test fun theBandComesFromAge() {
        assertEquals(111 to 130, Capture.band(BurnBand(), 35)) // 60-70 % of 185
        assertNull(Capture.band(BurnBand(), null))
        assertNull(Capture.band(BurnBand(), 5))
        assertEquals("0.9 ha", Capture.haWords(0.866))
        assertEquals("12 ha", Capture.haWords(12.2))
    }

    @Test fun registeredAndPrivate() {
        assertTrue(CaptureText.PRIVACY.contains("never leave the phone"))
        assertEquals(1, CaptureText.NUMS.size)
        val n = CaptureText.NUMS.first()
        assertTrue(n.not.endsWith(".") && n.weak.endsWith("."))
        assertFalse(Regex("level|points|XP|!").containsMatchIn(n.not + n.weak))
        assertTrue(CaptureText.FEATURES.keys.none { k -> n.whats.any { it.startsWith(k) || k.startsWith(it) } })
    }
}
