package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/*
 * Critic round 7, group 2 (air-dev's part): the after-midnight night's tail by the same gap as any piece (C-132) and the
 * nights older builds kept split, joined once at load (C-160). Made-up times, no real readings.
 */
class R60_R7Group2Test {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val day: LocalDate = LocalDate.of(2026, 12, 16)

    private fun at(h: Int, m: Int = 0, d: LocalDate = day): Instant = LocalDateTime.of(d, LocalTime.of(h, m)).atZone(zone).toInstant()
    private fun sleep(a: Instant, b: Instant, awake: Int = 20): Sleep {
        val bed = java.time.Duration.between(a, b).toMinutes().toInt()
        return Sleep(a, b, bed - awake, bed / 6, bed / 2, bed - awake - bed / 6 - bed / 2, awake)
    }

    // ---------------------------------------------------------------- C-132

    @Test
    fun c132TheTailOfAnAfterMidnightNightJoinsByTheSameGapAsAnyPiece() {
        val night = sleep(at(5), at(11, 40))
        // their usual gap is about 30 min: one minute more never splits the night
        for (gap in listOf(30, 31, 45, 59)) {
            val tail = sleep(at(11, 40).plusSeconds(gap * 60L), at(13, 30), awake = 5)
            val j = DayMath.join(listOf(night, tail), zone)
            assertEquals("gap $gap min: one night", 1, j.size)
            assertEquals(at(5), j[0].start)
            assertEquals(at(13, 30), j[0].end)
            val (n, naps) = DayMath.nightAndNaps(day, zone, listOf(night, tail))
            assertEquals(at(13, 30), n!!.end)
            assertTrue(naps.isEmpty())
        }
        // an hour or more apart: two sleeps, as for every other piece
        val apart = sleep(at(12, 40), at(13, 30), awake = 5)
        assertEquals(2, DayMath.join(listOf(night, apart), zone).size)
        // a night started the evening before keeps its afternoon nap a nap (round 5 C-121)
        val evening = sleep(at(23, 0, day.minusDays(1)), at(11, 40))
        val nap = sleep(at(12, 10), at(13, 30), awake = 5)
        assertEquals(2, DayMath.join(listOf(evening, nap), zone).size)
    }

    // ---------------------------------------------------------------- C-160

    @Test
    fun c160NightsKeptSplitByOlderBuildsAreJoinedAtTheFirstLoad() {
        val dir = tmp.newFolder("history")
        val old = day.minusDays(45) // older than the 30 days a read rebuilds
        val split = DayRec(old, steps = 6_000, night = sleep(at(5, 0, old), at(10, 50, old)), naps = listOf(sleep(at(11, 20, old), at(13, 30, old), awake = 5)))
        val other = old.minusDays(1)
        val evening = DayRec(other, steps = 7_000, night = sleep(at(23, 0, other.minusDays(1)), at(7, 0, other)), naps = listOf(sleep(at(14, 0, other), at(15, 0, other), awake = 5)))
        File(dir, "days.csv").writeText(DayRec.HEADER + "\n" + listOf(evening, split).joinToString("") { it.line() + "\n" })
        val a = Archive(dir, zone)
        a.load()
        val n = a.day(old)!!.night!!
        assertEquals("one night, as a read makes it now", at(5, 0, old), n.start)
        assertEquals(at(13, 30, old), n.end)
        assertTrue("the tail is no longer a nap", a.day(old)!!.naps.isEmpty())
        assertEquals("the 30-min gap is counted awake", 20 + 5 + 30, n.awake)
        assertEquals(split.night!!.asleep + split.naps[0].asleep, n.asleep)
        assertEquals("a night with a real afternoon nap is left as it was", evening, a.day(other))
        // saved at once; a second load finds nothing to join again
        val saved = File(dir, "days.csv").readLines().drop(1).mapNotNull(DayRec::parse).associateBy { it.date }
        assertEquals(n, saved.getValue(old).night)
        val bytes = File(dir, "days.csv").readBytes().toList()
        Archive(dir, zone).also { it.load() }
        assertEquals(bytes, File(dir, "days.csv").readBytes().toList())
        // what every reader of the kept days sees: one length, no 2 h jump at the 30-day line
        assertEquals(8 * 60 + 30, a.day(old)!!.night!!.inBed)
    }
}
