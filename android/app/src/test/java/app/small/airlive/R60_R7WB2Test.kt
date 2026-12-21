package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/*
 * Critic round 7, fork W phase B2 (minors): C-173's steps, trail, export and Google account leftovers, P-114 (the catch-up's
 * sums from the shown parts, the bars' caption) and P-120 (number formats and plurals on Trails and Places). Made-up data:
 * no person, no real place, no real body values.
 */
class R60_R7WB2Test {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val utc = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 3, 18) // a Wednesday

    // ---------------------------------------------------------------- C-173: the hourly fallback line

    /** No 10-minute blocks (phone only, before the band syncs): at 19:05 the line ends by 19:10, never at 20:00. */
    @Test fun c173TheHourlyStepsLineEndsAtNowNotAtTheHoursEnd() {
        val now = 19 * 60 + 5
        // the forecast's hours: by 1 o'clock .. by 19 o'clock, then the hour now is in (steps to now)
        val cum = List(20) { h -> if (h < 19) (h + 1) * 400 else 19 * 400 + 50 }
        val old = StepsNow.line(cum, 0, 8_000L)
        assertEquals(20 * 60, old.indexOfLast { it != null } * 60) // the old line's newest point: 20:00, 55 min ahead
        val p = StepsNow.lineNow(cum, 0, now, 8_000L)
        val last = p.indexOfLast { it != null }
        assertEquals(19 * 60 + 10, last * BandHistory.BIN_MIN) // the end of the block now is in
        assertTrue(last * BandHistory.BIN_MIN - now in 0 until BandHistory.BIN_MIN)
        assertEquals(8_000.0, p[last]!!, 0.0) // the hero's number, now
        assertEquals(7_600.0, p[19 * 6]!!, 0.0) // by 19:00, as the hourly line has it
        assertEquals(4_000.0, p[10 * 6]!!, 0.0) // by 10:00
        assertEquals(0.0, p[0]!!, 0.0)
        assertTrue(p.drop(last + 1).all { it == null })
        assertEquals(24 * 60 / BandHistory.BIN_MIN + 1, p.size)
        // with no phone steps on top, the newest point holds the steps so far (the hour now is in), still at now
        val q = StepsNow.lineNow(cum, 0, now, null)
        assertEquals(19 * 400 + 50.0, q[q.indexOfLast { it != null }]!!, 0.0)
        // a day that starts at 04:00 (fromH 4): now 19:05 is 15 h 5 m in
        val r = StepsNow.lineNow(cum, 4, now, 8_000L)
        assertEquals((15 * 60 + 10) / BandHistory.BIN_MIN, r.indexOfLast { it != null })
    }

    // ---------------------------------------------------------------- C-173: the trail's metres

    private fun walk(): List<Pt> {
        val out = ArrayList<Pt>()
        val lat0 = 0.5
        val lon0 = 0.5
        val mPerDegLat = 111_195.0
        var t = 1_000_000_000L
        var north = 0.0
        fun add(n: Double, e: Double) { out += Pt(t, lat0 + n / mPerDegLat, lon0 + e / mPerDegLat, acc = 8f, bpm = 100); t += 5_000L }
        repeat(180) { add(north, 0.0); north += 7.0 } // 15 min at 1.4 m/s, a fix every 5 s
        val stopAt = north - 7.0
        // a 5-min stop: the fixes jitter up to 2.5 m around the spot (under the 80 % of 8 m accuracy rule)
        repeat(60) { i -> add(stopAt + 2.5 * sin(i * 1.7), 2.5 * cos(i * 2.3)) }
        north = stopAt + 7.0
        repeat(180) { add(north, 0.0); north += 7.0 }
        return out
    }

    /** A walk with a 5-min stop of GPS jitter: the day trail's km are the recording's km (TrackMath's anchor rule). */
    @Test fun c173TheDayTrailCountsMetresByTheRecordingsRule() {
        val pts = walk()
        val gps = TrackMath.stats(pts).distanceM // what Workouts shows "by GPS" for a recording of these fixes
        var every = 0.0
        for (i in 1 until pts.size) every += TrackMath.dist(pts[i - 1], pts[i])
        assertTrue("the stop's jitter adds ${every - gps} m to a sum of every fix", every - gps > 100)
        val d = TrailMath.day(day, pts, emptyList(), null, utc)
        assertEquals(gps, d.movedKm * 1000, 1.0)
        assertEquals(gps, d.legs.sumOf { it.metres }, 1.0)
        assertEquals(Fmt.dist(gps), Fmt.dist(d.movedKm * 1000)) // "That day 2.5 km" = "2.5 km by GPS"
    }

    // ---------------------------------------------------------------- C-173: the nightly export below Android 10

    @Test fun c173NoNightlyExportBelowAndroid10AndTheWordsSayWhereAnExportGoes() {
        assertFalse(ExportPlan.nightOk(28))
        assertFalse(ExportPlan.nightOk(26))
        assertTrue(ExportPlan.nightOk(29))
        assertTrue(ExportPlan.nightOk(35))
        assertEquals("Downloads > Air Live", ExportPlan.whereFirst(29))
        val old = ExportPlan.whereFirst(28)
        assertFalse(old, old.contains("Downloads >"))
        assertTrue(old, old.startsWith("the share sheet that opens"))
        // the privacy words name both: Downloads on Android 10 and newer, the share sheet and no nightly export before
        val p = PrivacyText.paragraphs.first { it.contains("Export everything writes") }
        assertTrue(p, p.contains("Android 9 and older"))
        assertTrue(p, p.contains("no nightly export"))
    }

    // ---------------------------------------------------------------- C-173: the Google account after Delete all

    @Test fun c173DeleteAllDropsTheGoogleReadingsHeldInMemory() {
        val r = CloudReadings(1L, emptyList())
        val u = CloudUi(clientEnd = "ient", signedIn = true, health = true, readings = r, backups = emptyList())
        val c = u.cleared()
        assertNull(c.readings)
        assertTrue(c.signedIn) // the sign-in is a setting, not history: it stays
        assertEquals("ient", c.clientEnd)
        assertEquals(emptyList<DriveFile>(), c.backups) // the backups are in Drive, not on this phone
    }

    // ---------------------------------------------------------------- P-114: the sums from the shown parts

    /** An 8-week usual of x.5 (two middle weeks one step apart) rounds up on screen: the gap is from that shown usual. */
    @Test fun p114TheRaceGapIsTheShownNumbersApart() {
        val r = PaceRow(CatchKind.STEPS, 20_170.0, 14 * 60, UsualOf(12_505.5, 11_000.0, 14_000.0, 8, emptyList()), UsualOf(16_000.0, 15_000.0, 17_000.0, 8, emptyList()))
        assertEquals("12,506", Fmt.count(r.usual!!.median))
        assertEquals("You are 7,664 ahead at 14:00", CatchMath.raceLine(r))
        assertEquals("Ahead by 7,664 steps", CatchMath.byWords(r))
        val b = r.copy(now = 10_000.0)
        assertEquals("Ghost 2,506 steps ahead at 14:00", CatchMath.raceLine(b))
    }

    @Test fun p114TheWeeksSumsAreTheShownRowsAddedUp() {
        val k = CatchKind.STEPS
        val usual = HashMap<LocalDate, Double>()
        // four weeks before each day of this week: 10,000 .. 10,003, a median of 10,001.5 (shown 10,002)
        for (d in 0L..6L) for (w in 1L..4L) usual[CatchMath.monday(day).plusDays(d).minusWeeks(w)] = 10_000.0 + w - 1
        val values = mapOf(day.minusDays(2) to 9_000.0, day.minusDays(1) to 9_000.0)
        val w = CatchMath.week(k, values, usual, day, 5_000.0, 6_000.5)
        val rows = w.days.map { Fmt.count(it.usual!!.median) }
        assertEquals(List(7) { "10,002" }, rows)
        assertEquals(7 * 10_002.0, w.usualWeek!!, 0.0) // "of your usual 70,014": the seven rows added up
        assertEquals(2 * 10_002.0, w.usualPast!!, 0.0)
        assertEquals(2 * 10_002.0 + 6_001.0, w.usualSoFar!!, 0.0) // the finished days' usuals + today's usual by now, as shown
        assertEquals(23_000.0, w.soFar, 0.0)
        assertEquals(7 * 10_002.0 - 23_000.0, w.more!!, 0.0)
    }

    /** The full sample's catch-up pages: every sum on them is its shown parts added up, and the caption says what is drawn. */
    @Test fun p114TheCatchUpPagesAddUp() {
        val st = RedSample.full
        val race = paparazzi.shownOf("r7wb-p114catch", st, 0, listOf(X414b.ROUTE + "catch"))
        val line = race.first { it.startsWith("You are ") || it.startsWith("Ghost ") || it.startsWith("Even with") }
        val note = race.first { it.contains(" steps on the band today") && it.contains("your usual by then ") }
        val now = num(note.substringBefore(" steps on the band today"))
        val by = num(note.substringAfter("your usual by then ").substringBefore(", "))
        if (!line.startsWith("Even")) assertEquals(line, abs(now - by), num(Regex("[\\d,]+").find(line)!!.value))
        val week = paparazzi.shownOf("r7wb-p114week", st, 4, listOf(X414b.ROUTE + "catch/week"))
        val head = week.first { Regex("^[\\d,]+ of your usual [\\d,]+ steps$").matches(it) }
        val usualWeek = num(head.substringAfter("of your usual ").substringBefore(" steps"))
        val rows = week.mapNotNull { Regex("^(?:today so far · )?usual ([\\d,]+) steps$").find(it) }.take(7)
        assertEquals(7, rows.size)
        assertEquals(week.joinToString(" | ").take(900), rows.sumOf { num(it.groupValues[1]) }, usualWeek)
        val by2 = week.first { it.startsWith("By now in a usual week: ") }
        val parts = Regex("[\\d,]+").findAll(by2).map { num(it.value) }.toList()
        assertEquals(by2, parts[0], parts[1] + parts[2]) // "85,376 (the finished days' usuals 72,870 + today's usual by this time 12,506)"
        val past = rows.filter { !it.value.startsWith("today") }.sumOf { num(it.groupValues[1]) }
        assertEquals(by2, past, parts[1])
        assertTrue(week.contains("Bars: your days (today so far, in grey). Lines: each weekday's usual."))
        assertFalse(week.any { it.contains("today so far, lighter") })
    }

    private fun num(s: String): Long = s.filter { it.isDigit() }.toLong()

    // ---------------------------------------------------------------- P-120: numbers on Trails and Places

    private val bareKm = Regex("(^|[^\\d,.])\\d{4,}(\\.\\d)? km")

    @Test fun p120TrailsCarriesThousandsSeparatorsAndKmAmongKm() {
        val year = paparazzi.shownOf("r7wb-p120year", TrailTown.state(TrailRange.YEAR), 2, listOf("places"))
        assertFalse(year.filter { bareKm.containsMatchIn(it) }.joinToString(" | "), year.any { bareKm.containsMatchIn(it) })
        assertFalse(year.any { it == "0 m" || it.startsWith("0 m ") })
        assertTrue(year.joinToString(" | ").take(900), year.any { Regex("^[\\d,]+ days · [\\d,]+\\.\\d km$", RegexOption.IGNORE_CASE).matches(it) })
        assertTrue(year.any { Regex("\\d,\\d{3}\\.\\d km").containsMatchIn(it) })
        val dayPage = paparazzi.shownOf("r7wb-p120day", TrailTown.state(TrailRange.DAY), 2, listOf("places"))
        assertFalse(dayPage.any { bareKm.containsMatchIn(it) })
        // one km formatter: thousands separators, and none of a way of moving reads "0 m" among km
        assertEquals("1,715.6 km", trailKm(1_715.6))
        assertEquals("0 km", trailKm(0.0))
        assertEquals("0.6 km", trailKm(0.64))
        assertEquals("12.0 km", trailKm(12.0))
    }

    @Test fun p120PlacesCountsCarrySeparatorsAndOneStayIsOneStay() {
        // 40 min of walking, a fix every 2 s, each with the band's live heart rate: 1,200 points
        val t0 = sampleClock.millis() - 3 * 3_600_000L
        val pts = List(1_200) { i -> Pt(t0 + i * 2_000L, 0.5 + i * 2.8 / 111_195.0, 0.5, acc = 8f, bpm = 100) }
        val d = TrailMath.day(DayClock.today(sampleClock), pts, emptyList(), null, sampleClock.zone)
        assertEquals(1_200, d.liveHr)
        val base = RedSample.full
        val st = base.copy(
            noMap = true,
            trail = TrailUi(
                cfg = TrailCfg(on = true), allowed = true, bgAllowed = true, date = d.date, day = d, days = mapOf(d.date to d.movedKm), gpsMin = 40,
                places = listOf(PlaceSum(0.5, 0.5, null, 30, 1, 0, 0, 72, 900, null)),
            ),
        )
        val p = paparazzi.shownOf("r7wb-p120places", st, 2, listOf(PLACES_TOOLS_ROUTE))
        assertTrue(p.joinToString(" | ").take(900), p.any { it.startsWith("1 stay · ") })
        assertFalse(p.any { it.startsWith("1 stays") })
        assertTrue(p.any { it.startsWith("Heart colours: ${Fmt.count(d.liveHr)} points with the band's live heart rate") })
    }
}
