package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/*
 * Critic round 7, group 3 (air-dev's part): the backup's missing still fixes and recording barometer (C-167). Made-up
 * files, no real readings or places.
 */
class R60_R7Group3Test {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val today: LocalDate = LocalDate.of(2026, 12, 18)
    private val pw = "made-up pass 7".toCharArray()

    private fun backup(root: File): ByteArray {
        val out = ByteArrayOutputStream()
        SafeBackup.write(root, out, pw, Instant.parse("2026-12-18T09:00:00Z"), zone, rounds = 1_000)
        return out.toByteArray()
    }

    private fun put(root: File, n: String, t: String) = File(root, n).also { it.parentFile.mkdirs(); it.writeText(t) }

    // ---------------------------------------------------------------- C-167

    @Test
    fun c167TheBackupHoldsTheStillFixesAndEveryRecordingsBarometer() {
        SafeIo.reset(); SafeIo.setUp(null, false)
        val a = tmp.newFolder("a")
        val start = 1_765_000_000_000L
        put(a, "tracks/index.csv", "$start,${start + 3_600_000},2940,300\n")
        put(a, "tracks/$start.csv", "$start,10.0,20.0,5\n")
        put(a, "tracks/$start.hpa", "$start,1001.2\n${start + 5_000},1001.1\n")
        put(a, "trails/2026-12-10.stay", "1765340000000,10.0,20.0,8\n1765341000000,10.0,20.0,9\n") // a day in one place: still fixes only
        put(a, "trails/2026-12-11.csv", "1765420000000,10.0,20.0,5\n")
        put(a, "trails/2026-12-11.stay", "1765421000000,10.0,20.0,7\n")
        val names = SafeBackup.entries(a).map { it.first }
        for (n in listOf("tracks/$start.hpa", "trails/2026-12-10.stay", "trails/2026-12-11.stay")) {
            assertTrue("$n in the backup: $names", n in names)
            assertTrue("$n restorable", SafeRestore.allowed(n))
        }
        // a new phone: the recording with its barometer, the day in one place and the day with its still fixes come back
        val b = tmp.newFolder("b")
        val stage = File(b, "safe/restore/new")
        SafeRestore.stage(backup(a).inputStream(), pw, stage)
        val r = SafeRestore.merge(b, stage, today)
        assertEquals("$start,1001.2\n${start + 5_000},1001.1\n", File(b, "tracks/$start.hpa").readText())
        assertEquals(File(a, "trails/2026-12-10.stay").readText(), File(b, "trails/2026-12-10.stay").readText())
        assertEquals(File(a, "trails/2026-12-11.stay").readText(), File(b, "trails/2026-12-11.stay").readText())
        assertEquals(2, r.trails)
        assertEquals(1, r.recordings)
        // a phone that kept the day's points and some still fixes of its own gets the fixes it lacks, joined by time
        val c = tmp.newFolder("c")
        put(c, "trails/2026-12-11.csv", "1765420500000,10.0,20.0,5\n")
        put(c, "trails/2026-12-11.stay", "1765422000000,10.0,20.0,6\n")
        put(c, "tracks/index.csv", "$start,${start + 3_600_000},2940,300\n")
        put(c, "tracks/$start.csv", "$start,10.0,20.0,5\n")
        val stage2 = File(c, "safe/restore/new")
        SafeRestore.stage(backup(a).inputStream(), pw, stage2)
        SafeRestore.merge(c, stage2, today)
        assertEquals("the phone's own points stay", "1765420500000,10.0,20.0,5\n", File(c, "trails/2026-12-11.csv").readText())
        assertEquals("1765421000000,10.0,20.0,7\n1765422000000,10.0,20.0,6\n", File(c, "trails/2026-12-11.stay").readText())
        assertTrue("the recording the phone had gets its barometer", File(c, "tracks/$start.hpa").isFile)
    }

    // ---------------------------------------------------------------- C-152, C-153

    private val day: LocalDate = LocalDate.of(2026, 12, 16)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day): Instant = LocalDateTime.of(d, LocalTime.of(h, m)).atZone(zone).toInstant()
    private fun sleep(a: Instant, b: Instant, awake: Int = 10): Sleep {
        val bed = java.time.Duration.between(a, b).toMinutes().toInt()
        return Sleep(a, b, bed - awake, bed / 6, bed / 2, bed - awake - bed / 6 - bed / 2, awake)
    }

    @Test
    fun c152AShortNightThenANapIsNotHeldAllDay() {
        val night = sleep(at(5), at(7, 40))
        val nap = sleep(at(13), at(14), awake = 5)
        // a steady walk after the user is up: steps since any time before 13:00
        val steps: (Instant) -> Int = { t -> if (t.isBefore(at(13))) 1_500 else 200 }
        for (now in listOf(at(8, 30), at(12), at(15), at(23))) {
            val (n, naps) = DayMath.nightAndNaps(day, zone, listOf(night, nap).filter { it.end <= now }, now, steps)
            assertEquals("at ${now.atZone(zone).toLocalTime()}: the short night", night.start, n?.start)
            if (now.isAfter(at(14))) assertEquals(listOf(nap), naps)
        }
        val h = BandHistory.nightOf(listOf(night, nap), day.atStartOfDay(zone).toInstant(), zone, at(15), steps)
        assertEquals("the history picks the same night", night.start, h?.start)
        // round 8 C-152 replaced this expectation: back to bed within 2 h of the end is no longer held all day; it joins the
        // short night (05:00-10:30, the 80 min up counted awake) and settles at once (R60_R8BTest)
        val back = sleep(at(9), at(10, 30), awake = 5)
        assertEquals(at(10, 30), DayMath.nightAndNaps(day, zone, listOf(night, back), at(11, 30), steps).first?.end)
        assertEquals(night.start, DayMath.nightAndNaps(day, zone, listOf(night, back), null, steps).first?.start)
    }

    @Test
    fun c153ANightBrokenByAnHourAwakeIsOneNight() {
        // their 05:00-08:00, up 70 min, then 09:10-13:30
        val a = sleep(at(5), at(8))
        val b = sleep(at(9, 10), at(13, 30))
        val (n, naps) = DayMath.nightAndNaps(day, zone, listOf(a, b))
        assertEquals(at(5), n!!.start)
        assertEquals(at(13, 30), n.end)
        assertEquals(a.asleep + b.asleep, n.asleep)
        assertEquals("the 70 min up counted awake", a.awake!! + b.awake!! + 70, n.awake)
        assertTrue(naps.isEmpty())
        // a 23:00-02:30, up 75 min, 03:45-07:00 night: one night that wakes at 07:00
        val c = sleep(at(23, 0, day.minusDays(1)), at(2, 30))
        val d = sleep(at(3, 45), at(7))
        val m = DayMath.nightAndNaps(day, zone, listOf(c, d)).first!!
        assertEquals(at(23, 0, day.minusDays(1)), m.start)
        assertEquals(at(7), m.end)
        assertEquals(c.awake!! + d.awake!! + 75, m.awake)
        val h = BandHistory.nightOf(listOf(c, d), day.atStartOfDay(zone).toInstant(), zone)
        assertEquals(m, h)
        // a long afternoon sleep hours after a 07:00 wake stays apart: the night is still 23:00-07:00
        val night = sleep(at(23, 0, day.minusDays(1)), at(7))
        val afternoon = sleep(at(14), at(17, 30))
        assertEquals(night, DayMath.nightAndNaps(day, zone, listOf(night, afternoon)).first)
    }
}
