package app.small.airlive

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 6.0 row 1 fork B (critic round 3, C-53 a/b/c, C-69's read timeout, C-55's Today part): Fresh, KindCache, RlPace.vsUsual. */
class R60_1BTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 9)
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()
    private fun band(readAt: Instant, steps: Long? = 9_050) = BandDay(source = "org.example.band", excluded = emptyMap(), steps = steps, totalKcal = 2_140.0, readAt = readAt)

    @After fun midnightAgain() { DayClock.endMin = 0 }

    // ---------------------------------------------------------------- (a) a read from another day never stands as today's

    @Test fun yesterdaysReadIsNotTodaysAfterMidnight() {
        val old = band(at(d.minusDays(1), 23, 50))
        val s = UiState(history = old, hc = HcState.READY)
        assertFalse(HcFresh.readToday(old, d, zone))
        assertNull(HcFresh.day(s, d, zone))
        // the read of today stands
        val now = band(at(d, 0, 2))
        assertSame(now, HcFresh.day(s.copy(history = now), d, zone))
    }

    @Test fun withTheDayEndingAt4TheNightReadStillBelongsToYesterday() {
        DayClock.endMin = 240
        // 01:30 on the 10th is still the day of the 9th; 04:10 on the 10th is the 10th
        assertTrue(HcFresh.readToday(band(at(d.plusDays(1), 1, 30)), d, zone))
        assertFalse(HcFresh.readToday(band(at(d.plusDays(1), 1, 30)), d.plusDays(1), zone))
        assertTrue(HcFresh.readToday(band(at(d.plusDays(1), 4, 10)), d.plusDays(1), zone))
    }

    @Test fun theBoardSaysWhyBeforeTodaysFirstRead() {
        val old = band(at(d.minusDays(1), 23, 50))
        assertEquals("Not read yet today", HcFresh.wait(HcState.READY, old, d, zone)!!.first)
        assertTrue(HcFresh.wait(HcState.READY, old, d, zone)!!.second.contains("last read Tue 23:50"))
        assertEquals("Reading" to "Reading Health Connect…", HcFresh.wait(HcState.UNKNOWN, null, d, zone))
        assertEquals("Reading" to "Reading Health Connect…", HcFresh.wait(HcState.READING, null, d, zone))
        // a failed read: said, with the last read's time
        assertEquals("No data" to "Couldn't read Health Connect · last read Tue 23:50.", HcFresh.wait(HcState.ERROR, old, d, zone))
        assertEquals("No data" to "Couldn't read Health Connect.", HcFresh.wait(HcState.ERROR, null, d, zone))
        // today's read: nothing to wait for
        assertNull(HcFresh.wait(HcState.READY, band(at(d, 9, 0)), d, zone))
        assertNull(HcFresh.wait(HcState.ASK, null, d, zone))
    }

    // ---------------------------------------------------------------- (b) a failed read: older numbers with their time

    @Test fun aFailedReadShowsTheOlderNumbersWithTheirTime() {
        val today = band(at(d, 14, 5))
        assertEquals("Couldn't read Health Connect · showing 14:05", HcFresh.line(HcState.ERROR, today, null, d, zone))
        assertNull(HcFresh.line(HcState.READY, today, null, d, zone))
        // an older day's read: the board says "Not read yet today" itself, so no "showing" line
        assertNull(HcFresh.line(HcState.ERROR, band(at(d.minusDays(1), 22, 0)), null, d, zone))
        val part = HcPartial(setOf(Kind.STEPS), at(d, 13, 40))
        assertEquals("Part of Health Connect didn't answer · steps from 13:40 · trying again", HcFresh.line(HcState.READY, today, part, d, zone))
        assertEquals("Part of Health Connect didn't answer · heart rate and steps not read · trying again",
            HcFresh.line(HcState.READY, today, HcPartial(setOf(Kind.STEPS, Kind.HEART_RATE), null), d, zone))
        assertEquals("3 types", HcPartial(setOf(Kind.STEPS, Kind.HEART_RATE, Kind.SLEEP), null).words())
    }

    @Test fun retriesBackOffAndOnlyWhileOnScreen() {
        assertEquals(30_000L, HcFresh.retryMs(1))
        assertEquals(120_000L, HcFresh.retryMs(2))
        assertEquals(300_000L, HcFresh.retryMs(3))
        assertEquals(300_000L, HcFresh.retryMs(40))
        assertEquals(60_000L, HcFresh.READ_MS)
    }

    private fun row(k: Kind, h: Int, v: Double) = HcRow(k, "org.example.band", at(d, h), at(d, h, 30), v)

    @Test fun oneTypeThatFailsLeavesTheOthersAndKeepsItsRowsOfToday() = runBlocking {
        val cache = KindCache()
        val kinds = listOf(Kind.STEPS, Kind.HEART_RATE, Kind.SLEEP)
        // a good read at 13:40
        val first = cache.read(kinds, at(d, 13, 40), zone) { k -> listOf(row(k, 13, 1.0)) }
        assertEquals(3, first.rows.size)
        assertNull(first.partial)
        // at 14:05 the steps hit a rate limit (Health Connect's client throws IllegalStateException), sleep is refused
        val second = cache.read(kinds, at(d, 14, 5), zone) { k ->
            when (k) {
                Kind.STEPS -> throw IllegalStateException("Request rejected: rate limited")
                Kind.SLEEP -> throw SecurityException("not granted")
                else -> listOf(row(k, 14, 2.0))
            }
        }
        assertEquals(setOf(Kind.STEPS), second.failed)
        assertEquals(setOf(Kind.SLEEP), second.notAllowed)
        // the heart rate is new; the steps are the 13:40 rows, named with their time
        assertEquals(listOf(1.0, 2.0), second.rows.map { it.value })
        assertEquals(HcPartial(setOf(Kind.STEPS), at(d, 13, 40)), second.partial)
    }

    @Test fun keptRowsNeverCrossIntoTheNextDay() = runBlocking {
        val cache = KindCache()
        cache.read(listOf(Kind.STEPS, Kind.HEART_RATE), at(d, 23, 0), zone) { k -> listOf(row(k, 22, 5.0)) }
        val next = cache.read(listOf(Kind.STEPS, Kind.HEART_RATE), at(d.plusDays(1), 0, 10), zone) { k ->
            if (k == Kind.STEPS) throw IllegalStateException("busy") else emptyList()
        }
        assertTrue(next.rows.isEmpty())
        assertEquals(HcPartial(setOf(Kind.STEPS), null), next.partial)
    }

    @Test fun whenNothingReadsTheWholeReadFails() = runBlocking {
        val cache = KindCache()
        try {
            cache.read(listOf(Kind.STEPS, Kind.HEART_RATE), at(d, 9, 0), zone) { throw IllegalStateException("rate limited") }
            fail("a read where every type failed must fail")
        } catch (e: IllegalStateException) {
            assertEquals("rate limited", e.message)
        }
        // nothing allowed at all is not a failure
        val none = cache.read(emptyList(), at(d, 9, 0), zone) { emptyList() }
        assertTrue(none.rows.isEmpty() && none.partial == null)
    }

    @Test fun theTimeoutIsNeverSwallowedByOneType() = runBlocking {
        val cache = KindCache()
        try {
            cache.read(listOf(Kind.STEPS, Kind.HEART_RATE), at(d, 9, 0), zone) { k ->
                if (k == Kind.HEART_RATE) throw kotlinx.coroutines.CancellationException("60 s") else emptyList()
            }
            fail("the read's timeout must go up")
        } catch (e: kotlinx.coroutines.CancellationException) {
            assertEquals("60 s", e.message)
        }
    }

    // ---------------------------------------------------------------- (c) the merged steps never outlive the band count

    @Test fun aMergeMadeFromAnOlderBandCountGivesWay() {
        val day = band(at(d, 9, 0), steps = 9_050)
        // made at the last open from 2,000 band steps: stale, the band's 9,050 shows
        assertNull(HcFresh.merged(day, DaySteps(d, band = 2_000, phone = 140)))
        val same = DaySteps(d, band = 9_050, phone = 140)
        assertSame(same, HcFresh.merged(day, same))
        // phone only (no band steps yet today), or no read today: the phone's count stays
        val phone = DaySteps(d, band = null, phone = 1_200)
        assertSame(phone, HcFresh.merged(day, phone))
        assertSame(phone, HcFresh.merged(null, phone))
        assertNull(HcFresh.merged(day, null))
    }

    // ---------------------------------------------------------------- C-55 / P-32: today so far against the usual by now

    @Test fun burnedAndDistanceCompareWithTheUsualByThisTime() {
        assertEquals("+240" to true, RlPace.vsUsual(CatchKind.KCAL, 2_140.4, 1_900.2))
        assertEquals("−716" to false, RlPace.vsUsual(CatchKind.KCAL, 1_184.0, 1_900.0))
        assertEquals("Even" to true, RlPace.vsUsual(CatchKind.KCAL, 1_902.0, 1_900.0))
        // km rounded as shown before the gap is taken: 4.34 (shows 4.3) against 4.36 (shows 4.4) is −0.1, never −0.0
        assertEquals("−0.1" to false, RlPace.vsUsual(CatchKind.DIST, 4.34, 4.36))
        assertEquals("Even" to true, RlPace.vsUsual(CatchKind.DIST, 4.31, 4.34))
        assertEquals("+1.6" to true, RlPace.vsUsual(CatchKind.DIST, 6.9, 5.3))
        assertEquals("240 ahead", RlPace.vsTalk("+240"))
        assertEquals("716 behind", RlPace.vsTalk("−716"))
        assertEquals("even with it", RlPace.vsTalk("Even"))
    }
}
