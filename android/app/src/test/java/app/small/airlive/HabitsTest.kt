package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.9 fork H: P5 what a late night steals, P7 your real sleep need, P9 jet-lag plan, P11 sleep by place, T11 screen in the
 * dark, T15 your first hour, on made-up nights, alarm reads, screen spans and light samples (UTC). No real data.
 */
class HabitsTest {
    private val z: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 20)
    private val min = 60_000L
    private val nb = " "

    private fun at(d: LocalDate, clockMin: Int): Instant = d.atStartOfDay(z).toInstant().plusSeconds(clockMin * 60L)

    /** A night ending on [d]: begins at clock [bed] (the evening before when 12:00 or later) and ends at clock [wake]. */
    private fun night(d: LocalDate, bed: Int, wake: Int, asleep: Int = 420, deep: Int? = 90, rem: Int? = 100): Sleep {
        val start = if (bed >= 720) at(d.minusDays(1), bed) else at(d, bed)
        return Sleep(start, at(d, wake), asleep, deep, null, rem, null)
    }

    private fun day(d: LocalDate, n: Sleep?, steps: Int? = null, stress: Int? = null) = DayRec(d, steps = steps, night = n, stress = stress)

    /** [n] nights ending today and the [n]-1 days before, oldest first (k = 0 is the oldest). */
    private fun nights(n: Int, f: (Int, LocalDate) -> Sleep?): List<DayRec> = (0 until n).map { k ->
        val d = today.minusDays((n - 1 - k).toLong())
        day(d, f(k, d))
    }

    /** One alarm read long before everything, for a far-off alarm: every night reads as "no alarm" (NONE). */
    private val baseRead = AlarmRead(at(today.minusDays(100), 600).toEpochMilli(), at(today.plusDays(400), 600).toEpochMilli())

    /** The read of an alarm at clock [alarm] on [d] (read 10 minutes after the night began). */
    private fun alarmFor(n: Sleep, d: LocalDate, alarm: Int) = AlarmRead(n.start.toEpochMilli() + 10 * min, at(d, alarm).toEpochMilli())

    // ------------------------------------------------------------------------------------------------ P5

    @Test fun lateNightsAgainstTheOthers() {
        val days = nights(40) { k, d -> if (k % 8 == 0) night(d, 60, 420, deep = 60, rem = 70) else night(d, 23 * 60, 420) }
        val st = HabitsMath.steal(days, today, emptyList(), z)!!
        assertEquals(23 * 60, st.usualBed)
        assertEquals(7 * 60, st.usualWake)
        assertEquals(5, st.late.n)
        assertEquals(35, st.other.n)
        assertEquals(60.0, st.late.deep!!, 0.001)
        assertEquals(100.0, st.other.rem!!, 0.001)
        assertTrue(st.lateShows)
        // no alarm times kept: the alarm half says so instead of comparing
        assertNull(st.cut)
        assertFalse(st.cutShows)
        val line = HabitsWords.late(st)!!
        assertTrue(line, line.contains("30${nb}min less deep sleep and 30${nb}min less REM"))
        assertTrue(line, line.contains("(5 late nights, 35 others)"))
    }

    @Test fun usualBedtimeAcrossMidnight() {
        val beds = listOf(23 * 60 + 50, 10, 20, 30, 23 * 60 + 40)
        val days = nights(5) { k, d -> night(d, beds[k], 420) }
        val st = HabitsMath.steal(days, today, emptyList(), z)!!
        assertEquals(10, st.usualBed) // 00:10, the middle of 23:40 .. 00:30
        assertEquals(0, st.late.n)
    }

    @Test fun lateNeedsEnoughStagedNights() {
        val days = nights(20) { k, d -> if (k < 2) night(d, 90, 480) else if (k < 4) night(d, 90, 480, deep = null, rem = null) else night(d, 23 * 60, 420) }
        val st = HabitsMath.steal(days, today, emptyList(), z)!!
        assertEquals(4, st.late.n)
        assertEquals(2, st.late.staged)
        assertFalse(st.lateShows)
        assertNull(HabitsWords.late(st))
        // under 5 nights: nothing
        assertNull(HabitsMath.steal(nights(4) { _, d -> night(d, 23 * 60, 420) }, today, emptyList(), z))
    }

    @Test fun alarmCutShortAgainstWokeByYourself() {
        val reads = arrayListOf(baseRead)
        val days = nights(40) { k, d ->
            if (k % 5 == 1) night(d, 23 * 60, 5 * 60 + 30, asleep = 360, deep = 80, rem = 60).also { reads += alarmFor(it, d, 5 * 60 + 25) }
            else night(d, 23 * 60, 420)
        }
        val st = HabitsMath.steal(days, today, reads, z)!!
        assertEquals(8, st.cut!!.n)
        assertEquals(32, st.natural!!.n)
        assertTrue(st.cutShows)
        val line = HabitsWords.cut(st)!!
        assertTrue(line, line.contains("40${nb}min less REM and 10${nb}min less deep sleep"))
        assertTrue(line, line.endsWith("(8 and 32 mornings)."))
    }

    @Test fun taggedDaysAreLeftOut() {
        val days = nights(10) { _, d -> night(d, 23 * 60, 420) }
        val st = HabitsMath.steal(days, today, emptyList(), z, setOf(today, today.minusDays(1)))!!
        assertEquals(8, st.nights)
        assertEquals(2, st.tagged)
    }

    // ------------------------------------------------------------------------------------------------ P7

    @Test fun realNeedFromNightsWithNoAlarmAndNoDebt() {
        val days = nights(20) { _, d -> night(d, 23 * 60, 7 * 60 + 30, asleep = 490) }
        val r = HabitsMath.realNeed(days, today, listOf(baseRead), 480)
        assertEquals(20, r.looked)
        assertEquals(3, r.debtUnknown) // the first three nights have under 3 nights before them
        assertEquals(17, r.nights.size)
        assertEquals(490, r.median)
        assertEquals(490, r.offer)
        assertEquals(today, r.nights.first().date)
        assertEquals(WakeKind.NONE, r.nights.first().kind)
        assertEquals("Of the last 20 nights, 17 counted: 3 had too few nights before to know the debt.", HabitsWords.needLeftOut(r))
    }

    @Test fun realNeedLeavesOutAlarmMornings() {
        val reads = arrayListOf(baseRead)
        val days = nights(20) { k, d ->
            night(d, 23 * 60, 7 * 60 + 30, asleep = 490).also { n ->
                when (k % 4) {
                    0 -> reads += alarmFor(n, d, 7 * 60 + 25)   // rang as you woke: ALARM
                    1 -> reads += alarmFor(n, d, 8 * 60)        // woke 30 min before it: BEFORE, counts
                    2 -> reads += alarmFor(n, d, 7 * 60)        // woke 30 min after it: AFTER
                }
            }
        }
        val r = HabitsMath.realNeed(days, today, reads, 480)
        assertEquals(10, r.alarm)
        assertEquals(1, r.debtUnknown) // night 1 (night 0 rang an alarm, night 2 woke after one, night 3 has 3 nights before)
        assertEquals(9, r.nights.size)
        assertTrue(r.nights.any { it.kind == WakeKind.BEFORE })
        assertTrue(HabitsWords.needNight(r.nights.first { it.kind == WakeKind.BEFORE }).startsWith("Woke before the alarm"))
    }

    @Test fun realNeedWithoutAlarmTimesOrInDebt() {
        val days = nights(20) { _, d -> night(d, 23 * 60, 7 * 60 + 30, asleep = 490) }
        val none = HabitsMath.realNeed(days, today, emptyList(), 480)
        assertEquals(20, none.noRecord)
        assertNull(none.median)
        assertNull(none.offer)
        // alarm times kept from night 10 on: the 10 before cannot be told apart
        val from = days[10].night!!.start.toEpochMilli() - min
        val half = HabitsMath.realNeed(days, today, listOf(AlarmRead(from, at(today.plusDays(400), 600).toEpochMilli())), 480)
        assertEquals(10, half.noRecord)
        assertEquals(10, half.nights.size)
        // short nights first: the debt going in keeps every later night out
        val debt = nights(20) { k, d -> night(d, 23 * 60, 7 * 60 + 30, asleep = if (k < 10) 400 else 490) }
        val r = HabitsMath.realNeed(debt, today, listOf(baseRead), 480)
        assertEquals(17, r.inDebt)
        assertNull(r.median)
        assertTrue(HabitsWords.needLeftOut(r).contains("17 had 30 min or more of sleep debt going in"))
        // tagged
        assertEquals(1, HabitsMath.realNeed(days, today, listOf(baseRead), 480, setOf(today)).tagged)
    }

    @Test fun offerIsRoundedAndKeptWithinTheStepperLimits() {
        assertEquals(485, HabitsMath.offer(487.0))
        assertEquals(495, HabitsMath.offer(492.5))
        assertEquals(300, HabitsMath.offer(250.0)) // round 5 C-121: the setting's 5 to 11 h
        assertEquals(660, HabitsMath.offer(700.0))
    }

    // ------------------------------------------------------------------------------------------------ P9

    private val utc: ZoneId = ZoneOffset.UTC

    @Test fun flyingEastMovesBedEarlierWithMorningLight() {
        val trip = Trip("Asia/Tokyo", LocalDate.of(2026, 12, 20))
        val p = JetLag.plan(trip, utc, 23 * 60, 7 * 60, 20)!!
        assertEquals(540, p.diff)
        assertTrue(p.east)
        assertEquals(3, p.days.size)
        assertEquals(listOf(22 * 60, 21 * 60, 20 * 60), p.days.map { it.bed })
        assertEquals(listOf(6 * 60, 5 * 60, 4 * 60), p.days.map { it.wake })
        assertEquals(LocalDate.of(2026, 12, 17), p.days.first().date)
        assertEquals(LocalDate.of(2026, 12, 19), p.days.last().date)
        // east: bright light for 2 h from waking, dim for the 3 h before bed
        assertEquals(6 * 60 to 8 * 60, p.days.first().seek)
        assertEquals(19 * 60 to 22 * 60, p.days.first().avoid)
        assertEquals(360, p.rest)
        assertEquals(6, p.after)
        assertEquals("Tokyo", p.city)
        assertNotNull(p.sun)
    }

    @Test fun flyingWestMovesBedLaterWithEveningLight() {
        val p = JetLag.plan(Trip("America/New_York", LocalDate.of(2026, 12, 20)), utc, 23 * 60, 7 * 60, 20)!!
        assertEquals(-300, p.diff)
        assertFalse(p.east)
        assertEquals(listOf(0, 60, 120), p.days.map { it.bed })
        assertEquals(21 * 60 to 0, p.days.first().seek) // the 3 h before the new bedtime
        assertEquals(8 * 60 to 10 * 60, p.days.first().avoid)
        assertEquals(120, p.rest)
        assertEquals(2, p.after)
    }

    @Test fun halfHourStepsAndSmallShifts() {
        val p = JetLag.plan(Trip("Europe/Paris", LocalDate.of(2026, 12, 20), 30), utc, 23 * 60, 7 * 60, 20)!!
        assertEquals(60, p.diff)
        assertEquals(listOf(30, 60), p.days.map { it.moved })
        assertEquals(0, p.rest)
        assertEquals(0, p.after)
        val same = JetLag.plan(Trip("Europe/London", LocalDate.of(2026, 12, 20)), utc, 23 * 60, 7 * 60, 20)!!
        assertEquals(0, same.diff)
        assertTrue(same.days.isEmpty())
        assertNull(JetLag.plan(Trip("Nowhere/Zone", LocalDate.of(2026, 12, 20)), utc, 23 * 60, 7 * 60, 20))
    }

    @Test fun differenceTakesTheShortWayRound() {
        // +13 against -10 in December: 23 h one way, 1 h the other
        assertEquals(60, JetLag.diff(ZoneId.of("Pacific/Auckland"), ZoneId.of("Pacific/Honolulu"), LocalDate.of(2026, 12, 20)))
        assertEquals(-60, JetLag.diff(ZoneId.of("Pacific/Honolulu"), ZoneId.of("Pacific/Auckland"), LocalDate.of(2026, 12, 20)))
        // summer time on the travel date is counted
        assertEquals(60, JetLag.diff(utc, ZoneId.of("Europe/London"), LocalDate.of(2026, 7, 1)))
        // as the clocks read: 23 h apart, and the plan keeps both
        assertEquals(-1380, JetLag.clock(ZoneId.of("Pacific/Auckland"), ZoneId.of("Pacific/Honolulu"), LocalDate.of(2026, 12, 20)))
        val far = JetLag.plan(Trip("Pacific/Auckland", LocalDate.of(2026, 12, 20)), utc, 23 * 60, 7 * 60, 20)!!
        assertEquals(780, far.clock)
        assertEquals(-660, far.diff)
        assertFalse(far.east)
    }

    @Test fun sunriseAtTheDestinationCity() {
        val p = JetLag.plan(Trip("Europe/London", LocalDate.of(2026, 6, 21)), utc, 23 * 60, 7 * 60, 20)!!
        val rise = Instant.ofEpochMilli(p.sun!!.first).atZone(ZoneId.of("Europe/London")).toLocalTime()
        val set = Instant.ofEpochMilli(p.sun!!.second).atZone(ZoneId.of("Europe/London")).toLocalTime()
        assertTrue("$rise", abs(rise.hour * 60 + rise.minute - (4 * 60 + 43)) <= 6)
        assertTrue("$set", abs(set.hour * 60 + set.minute - (21 * 60 + 21)) <= 6)
        // 5.2 B2: a zone outside the old 60-city table has its place and sun times now (every IANA zone)
        val u = JetLag.plan(Trip("Asia/Ulaanbaatar", LocalDate.of(2026, 6, 21)), utc, 23 * 60, 7 * 60, 20)!!
        assertNotNull(u.sun)
        assertEquals("Ulaanbaatar", u.city)
        // a zone with no place (a fixed offset): no sun times, the plan still stands
        val q = JetLag.plan(Trip("Etc/GMT-8", LocalDate.of(2026, 6, 21)), utc, 23 * 60, 7 * 60, 20)!!
        assertNull(q.sun)
        assertNull(q.city)
    }

    @Test fun tripLineRoundTripAndZoneSearch() {
        val t = Trip("Asia/Tokyo", LocalDate.of(2026, 12, 20), 30)
        assertEquals(t, Trip.parse(t.line()))
        assertEquals(60, Trip.parse("Asia/Tokyo,2026-12-20,45")!!.shift)
        assertNull(Trip.parse("Nowhere/Zone,2026-12-20,60"))
        assertNull(Trip.parse("Asia/Tokyo"))
        val all = listOf("Asia/Tokyo", "Europe/London", "Etc/GMT+5", "UTC", "America/New_York", "Asia/Tomsk", "Pacific/Auckland")
        assertEquals(listOf("Asia/Tokyo", "Asia/Tomsk"), JetLag.zones(all, "to"))
        assertEquals(listOf("America/New_York"), JetLag.zones(all, "new y"))
        // empty search: the table's zones, by city
        assertEquals(listOf("Pacific/Auckland", "Europe/London", "America/New_York", "Asia/Tokyo"), JetLag.zones(all, ""))
        assertEquals("Kuala Lumpur", JetLag.cityName("Asia/Kuala_Lumpur"))
    }

    // ------------------------------------------------------------------------------------------------ P11

    private fun placed(dom: Int, place: String?, home: Boolean = false, asleep: Int = 420, deep: Int? = 80, fall: Int? = 12) =
        PlacedNight(LocalDate.of(2026, 3, dom), place, home, asleep, deep, fall)

    @Test fun nightsGroupedByPlace() {
        val away = mapOf(5 to "Place 2", 6 to "Place 2", 7 to "Place 2", 12 to "Elsewhere", 13 to "Elsewhere", 20 to "Place 3", 21 to "Place 3", 22 to "Place 3")
        val firsts = setOf(5, 12, 20)
        val ns = (1..30).map { d ->
            when {
                d in away -> if (d in firsts) placed(d, away[d], asleep = 380, deep = 50, fall = 30) else placed(d, away[d], asleep = 420, deep = 70, fall = 15)
                d % 7 == 0 -> placed(d, null)
                else -> placed(d, "Home", home = true, asleep = 450, deep = 90, fall = 10)
            }
        }
        val p = HabitsMath.byPlace(ns)
        assertEquals(30, p.nights)
        assertEquals(28, p.located) // 14 and 28 have no place (7 and 21 are away)
        assertEquals(listOf("Home", "Place 2", "Place 3"), p.rows.map { it.place })
        assertTrue(p.rows.first().home)
        assertEquals(1, p.small) // Elsewhere: 2 nights
        assertEquals(3, p.firstN)
        assertEquals(5, p.laterN)
        assertEquals(380.0, p.first!!.asleep, 0.001)
        assertEquals(420.0, p.later!!.asleep, 0.001)
        val line = HabitsWords.away(p)!!
        assertTrue(line, line.contains("40${nb}min less sleep, 20${nb}min less deep sleep, 15${nb}min longer to fall asleep"))
        assertTrue(line, line.endsWith("(3 and 5 nights)."))
    }

    @Test fun nightsAwayNeedHomeAndThreeOfEach() {
        val noHome = HabitsMath.byPlace((1..10).map { placed(it, "Place 2") })
        assertFalse(noHome.homeKnown)
        assertNull(noHome.first)
        assertEquals(1, noHome.rows.size)
        val few = HabitsMath.byPlace((1..10).map { if (it == 4 || it == 5) placed(it, "Place 2") else placed(it, "Home", true) })
        assertEquals(1, few.firstN)
        assertNull(few.first)
        assertNull(HabitsWords.away(few))
        val wifi = HabitsMath.byPlace(listOf(placed(1, "Home", true).copy(via = "wifi"), placed(2, "Home", true).copy(via = "trail")))
        assertEquals(1, wifi.viaWifi)
    }

    @Test fun fallAsleepFromTheTimerElseTheBandsFirstStage() {
        val s = at(today, 0).toEpochMilli()
        val n = NightRuns(s, s + 400 * min, listOf(StageRun(s, s + 14 * min, 0), StageRun(s + 14 * min, s + 60 * min, 2), StageRun(s + 60 * min, s + 90 * min, 3)))
        assertEquals(14, HabitsMath.bandFall(n))
        assertNull(HabitsMath.bandFall(NightRuns(s, s + 400 * min, emptyList())))
        assertNull(HabitsMath.bandFall(NightRuns(s, s + 400 * min, listOf(StageRun(s, s + 400 * min, 0)))))
        val results = listOf(
            LabResult(s - 60 * min, Eve.A19_KEY, 12.4), LabResult(s - 300 * min, Eve.A19_KEY, 40.0),
            LabResult(s - 30 * min, "lab.other", 3.0), LabResult(s + 500 * min, Eve.A19_KEY, 20.0),
        )
        assertEquals(12, HabitsMath.a19(results, s, s + 400 * min))
        assertNull(HabitsMath.a19(results, s + 1000 * min, s + 1200 * min))
    }

    // ------------------------------------------------------------------------------------------------ T11

    @Test fun screenMinutesSplitByTheRoomLight() {
        val t0 = at(today, 22 * 60).toEpochMilli()
        val m0 = t0 / min
        val lux = (0 until 3).associate { (m0 + it) to 2f } + (3 until 7).associate { (m0 + it) to 50f }
        assertEquals(Triple(3, 4, 3), HabitsMath.split(listOf(t0 to t0 + 10 * min), lux, t0 - 60 * min, t0 + 60 * min))
        // a span that starts mid-minute counts the minutes whose start it covers
        assertEquals(Triple(2, 4, 3), HabitsMath.split(listOf(t0 + 30_000 to t0 + 10 * min), lux, t0 - 60 * min, t0 + 60 * min))
        // only the asked window
        assertEquals(Triple(0, 4, 0), HabitsMath.split(listOf(t0 to t0 + 10 * min), lux, t0 + 3 * min, t0 + 7 * min))
        // exactly 5 lux counts as lit
        assertEquals(Triple(0, 1, 0), HabitsMath.split(listOf(t0 to t0 + min), mapOf(m0 to 5f), t0, t0 + min))
    }

    @Test fun oneNightByHourAndTheTwoHoursBeforeSleep() {
        val y = today.minusDays(1)
        val a = at(y, 22 * 60).toEpochMilli()
        val b = at(y, 23 * 60).toEpochMilli()
        val spans = listOf(a to a + 30 * min, b to b + 20 * min)
        val lux = (0 until 30).associate { (a / min + it) to 1f } + (0 until 20).associate { (b / min + it) to 100f }
        val n = HabitsMath.darkNight(today, z, spans, lux, at(y, 23 * 60 + 30).toEpochMilli(), 18, false)
        assertEquals(12, n.hours.size)
        assertEquals(18, n.hours.first().hour)
        assertEquals(5, n.hours.last().hour)
        assertEquals(30, n.hours.first { it.hour == 22 }.dark)
        assertEquals(20, n.hours.first { it.hour == 23 }.lit)
        assertEquals(30, n.dark2h)
        assertEquals(50, n.screen2h)
        assertEquals(50, n.sampled2h)
        assertEquals(n, DarkNight.parse(n.line()))
        assertNull(DarkNight.parse("2026-03-20,1,2"))
        // no night: no 2 hours before
        assertNull(HabitsMath.darkNight(today, z, spans, lux, null, null, false).dark2h)
    }

    private fun dn(d: LocalDate, dark: Int, fall: Int?, screen: Int = 60, sampled: Int = 60) =
        DarkNight(d, listOf(HourDark(22, dark, screen - dark, 0)), dark, screen, sampled, fall, false)

    @Test fun darkMinutesLinkedToFallingAsleep() {
        val ns = (0 until 12).map { k -> if (k % 2 == 0) dn(today.minusDays(k.toLong()), 40, 25) else dn(today.minusDays(k.toLong()), 5, 10) }
        val r = HabitsMath.dark(ns, today)!!
        val k = r.link!!
        assertEquals(6, k.moreN)
        assertEquals(6, k.fewerN)
        assertEquals(25.0, k.more, 0.001)
        assertEquals(10.0, k.fewer, 0.001)
        assertEquals(23, k.cut)
        assertEquals(12, r.nights)
        assertEquals(today, r.last!!.date)
        assertEquals(6 * 40 + 6 * 5, r.dark)
        val line = HabitsWords.link(k)
        assertTrue(line, line.contains("you took 15${nb}min longer to fall asleep"))
        // 14 nights summed at most
        assertEquals(14, HabitsMath.dark((0 until 20).map { dn(today.minusDays(it.toLong()), 10, null) }, today)!!.nights)
    }

    @Test fun theLinkNeedsSampledNightsWithAFallTime() {
        val few = (0 until 8).map { k -> dn(today.minusDays(k.toLong()), if (k % 2 == 0) 40 else 5, 20) }
        assertNull(HabitsMath.dark(few, today)!!.link)
        // half the screen minutes unsampled or no fall time: not used
        val ns = (0 until 12).map { k -> dn(today.minusDays(k.toLong()), if (k % 2 == 0) 40 else 5, 20, sampled = if (k < 4) 20 else 60) } +
            (12 until 16).map { k -> dn(today.minusDays(k.toLong()), 30, null) }
        val r = HabitsMath.dark(ns, today)!!
        assertEquals(8, r.linkNights)
        assertNull(r.link)
        assertNull(HabitsMath.dark(emptyList(), today))
    }

    // ------------------------------------------------------------------------------------------------ T15

    @Test fun firstHourTimesAndEarlyAgainstLateStarts() {
        val days = (0..20).map { k ->
            val d = today.minusDays(k.toLong())
            val early = k % 2 == 0
            day(d, night(d, 23 * 60, 7 * 60, asleep = if (k % 2 == 1) 450 else 400), steps = if (early) 9000 else 6000, stress = if (early) 30 else 60)
        }
        val ms = (0..20).map { k ->
            val d = today.minusDays(k.toLong())
            FirstMorning(d, at(d, 7 * 60).toEpochMilli(), if (k % 2 == 0) 5 else 40, null, false, null, 3)
        }
        val f = HabitsMath.firstHour(ms, days, today)
        assertEquals(today, f.mornings.first().date)
        assertEquals(21, f.mornings.size)
        assertEquals(20, f.stepsN) // today is left out of the comparison
        assertEquals(23, f.cut) // the middle of 10 x 5 and 10 x 40
        assertEquals(9000.0, f.steps!!.early, 0.001)
        assertEquals(6000.0, f.steps!!.late, 0.001)
        assertEquals(30.0, f.stress!!.early, 0.001)
        // the next night: an early start (k even) is followed by the night ending on k - 1 (odd, 450)
        assertEquals(450.0, f.sleep!!.early, 0.001)
        assertEquals(3, HabitsWords.pairs(f).size)
        assertEquals("Early starts went with 3,000 more steps that day (10 and 10 days)", HabitsWords.trend(f))
        // no first steps at all: no middle, no comparison
        val none = HabitsMath.firstHour(ms.map { it.copy(steps = null) }, days, today)
        assertNull(none.cut)
        assertNull(none.steps)
        assertNull(HabitsWords.trend(none))
    }

    @Test fun firstsFromWakeAndTheMorningCard() {
        val wake = at(today, 7 * 60).toEpochMilli()
        val habits = listOf(wake - 10 * min to "coffee", wake + 40 * min to "coffee", wake + 20 * min to "alcohol", at(today, 18 * 60 + 30).toEpochMilli() to "coffee")
        assertEquals(wake + 40 * min, HabitsMath.firstCoffee(habits, wake, z))
        assertNull(HabitsMath.after(wake, wake - min))
        assertEquals(40, HabitsMath.after(wake, wake + 40 * min))
        val m = FirstMorning(today, wake, 6, null, true, 40, null)
        assertEquals("steps 6${nb}min · daylight none seen · coffee 40${nb}min · screen not seen", HabitsWords.firsts(m))
        assertEquals("daylight not sampled", HabitsWords.firsts(m.copy(lightSampled = false)).split(" · ")[1])
        // the Today card: from the wake to 12:00 that day
        assertTrue(HabitsMath.morningShows(m, wake + 30 * min, z))
        assertFalse(HabitsMath.morningShows(m, wake - 30 * min, z))
        assertFalse(HabitsMath.morningShows(m, at(today, 12 * 60 + 5).toEpochMilli(), z))
        assertFalse(HabitsMath.morningShows(m.copy(date = today.minusDays(1)), wake + 30 * min, z))
        assertFalse(HabitsMath.morningShows(null, wake, z))
    }

    // ------------------------------------------------------------------------------------------------ texts

    @Test fun trustListsAndPrivacy() {
        assertTrue(HabitsText.PRIVACY.contains("private storage"))
        assertFalse(HabitsText.PRIVACY.contains('!'))
        for (n in HabitsText.NUMS) for (t in listOf(n.not, n.weak)) assertTrue(n.id, t.endsWith("."))
        assertEquals(setOf("Your first hour"), HabitsText.CARDS.keys)
        assertEquals(HabitsText.CARDS.keys, HabitsText.NO_SUM.keys)
    }
}
