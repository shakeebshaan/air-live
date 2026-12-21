package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset

/** 4.14b fork D: X17-X21 on made-up days (no real person's values). */
class PatternsTest {
    private val zone = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 6, 1) // a Monday

    /** A day's hours: worn every minute of every hour, [steps] an hour (by hour), zone and stress minutes when given. */
    private fun hours(d: LocalDate, steps: (Int) -> Int, zone: ((Int) -> Int)? = null, stress: ((Int) -> Int)? = null): PatHours =
        PatHours(
            d, IntArray(24) { steps(it) }, IntArray(24) { 60 }, IntArray(24) { 60 * 70 }, null,
            stress?.let { f -> IntArray(24) { f(it) } }, zone?.let { f -> IntArray(24) { f(it) } },
        )

    /** A small fixed wobble that does not follow the week (period 11). */
    private fun wobble(d: LocalDate): Int = ((d.toEpochDay() % 11).toInt() + 11) % 11

    private fun night(d: LocalDate, asleep: Int, bedHour: Int = 23): Sleep {
        val start = d.minusDays(1).atStartOfDay(zone).toInstant().plusSeconds(bedHour * 3600L)
        return Sleep(start, start.plusSeconds((asleep + 20) * 60L), asleep)
    }

    // ------------------------------------------------------------ hours (X18 input)

    @Test fun hoursOfCountsStepsWornZoneStressAndSleepByHour() {
        val d = LocalDate.of(2026, 3, 4)
        val hr = IntArray(1440)
        val st = IntArray(1440)
        for (i in 480 until 540) { hr[i] = 140; st[i] = 10 } // 08:00 a brisk hour
        for (i in 840 until 900) hr[i] = 100 // 14:00 sitting with the heart 40 over resting
        val m = Minutes(d, hr, st)
        val sleep = Sleep(d.atStartOfDay(zone).toInstant(), d.atStartOfDay(zone).toInstant().plusSeconds(6 * 3600L), 360)
        val h = Patterns.hoursOf(m, listOf(sleep), 60.0, Zones(35, 58), zone)
        assertEquals(600, h.steps[8])
        assertEquals(60, h.worn[8])
        assertEquals(60, h.worn[14])
        assertEquals(0, h.worn[3])
        assertEquals(60, h.zone!![8]) // 140 bpm is zone 2 or above for age 35, resting 58
        assertEquals(0, h.zone!![14])
        assertEquals(60, h.stress!![14]) // still, 20+ over resting
        assertEquals(0, h.stress!![8]) // moving: not stress
        assertEquals(60, h.sleep!![2])
        assertEquals(0, h.sleep!![7])
        // no night known, no resting heart rate, no zones: those stay unknown, not zero
        val bare = Patterns.hoursOf(m, null, null, null, zone)
        assertNull(bare.sleep)
        assertNull(bare.stress)
        assertNull(bare.zone)
    }

    @Test fun cellNeedsHalfAnHourWornAndHeartTwentyMinutes() {
        val d = LocalDate.of(2026, 3, 4)
        val h = PatHours(d, IntArray(24) { 500 }, IntArray(24) { if (it == 5) 25 else 60 }, IntArray(24) { if (it == 5) 25 * 80 else 60 * 70 }, null, null, null)
        assertNull(Patterns.cell(h, HourNum.STEPS, 5))
        assertEquals(500.0, Patterns.cell(h, HourNum.STEPS, 6)!!, 1e-9)
        assertEquals(80.0, Patterns.cell(h, HourNum.HEART, 5)!!, 1e-9)
        assertEquals(25.0, Patterns.cell(h, HourNum.WORN, 5)!!, 1e-9)
        assertNull(Patterns.cell(h, HourNum.SLEEP, 5))
        assertNull(Patterns.cell(h, HourNum.ZONE, 6))
    }

    // ------------------------------------------------------------ X18

    @Test fun hourMapIsTheMedianPerWeekdayAndHourWithItsDays() {
        // 4 weeks: Mondays 08:00 have 1,000, 3,000 (a tagged day, left out), 2,000 and 4,000 steps; today is never counted
        val mondays = listOf(today.minusWeeks(4), today.minusWeeks(3), today.minusWeeks(2), today.minusWeeks(1))
        val values = listOf(1000, 3000, 2000, 4000)
        val days = mondays.mapIndexed { k, d -> hours(d, { h -> if (h == 8) values[k] else 100 }) } +
            hours(today, { 99_999 }) + hours(today.minusDays(1), { h -> if (h == 8) 50 else 100 }) // a Sunday: 1 day only
        val m = Patterns.hourMap(days, HourNum.STEPS, today, skip = setOf(today.minusWeeks(3)))
        assertEquals(2000.0, m.med[0][8]!!, 1e-9) // median of 1,000, 2,000, 4,000
        assertEquals(3, m.n[0][8])
        assertNull(m.med[6][8]) // one Sunday: under 3 days
        assertEquals(1, m.n[6][8])
        assertEquals(4, m.days) // 3 Mondays + the Sunday
        assertEquals(today.minusWeeks(4), m.from)
        assertEquals(today.minusDays(1), m.to)
        assertEquals(Triple(0, 8, 2000.0), m.top)
        assertEquals(24, m.shown) // the Mondays' 24 hours
    }

    @Test fun hourMapLeavesOutDaysOlderThanTheWindow() {
        val old = (1..5).map { hours(today.minusDays(Patterns.DAYS + 7L * it), { 1000 }) }
        val m = Patterns.hourMap(old, HourNum.STEPS, today)
        assertEquals(0, m.days)
        assertEquals(0, m.shown)
        assertNull(m.top)
    }

    // ------------------------------------------------------------ X17

    private fun window(): List<LocalDate> = (1..Patterns.DAYS).map { today.minusDays(it.toLong()) }

    @Test fun findsAWednesdayAfternoonWithFewerStepsAndPassesTheChanceCheck() {
        val hrs = window().map { d ->
            val low = d.dayOfWeek == DayOfWeek.WEDNESDAY
            hours(d, { h -> if (h in 12 until 18) (if (low) 300 else 500) + 10 * wobble(d) else 400 + 10 * wobble(d) })
        }
        val f = Patterns.find(PatIn(today, emptyList(), hours = hrs, zone = zone))
        val top = f.shown.first()
        assertEquals(PatNum.STEPS, top.num)
        assertEquals(DayOfWeek.WEDNESDAY, top.weekday)
        assertTrue(top.pass && top.big)
        assertTrue(top.diff < 0)
        assertEquals(26, top.n)
        assertEquals(Patterns.DAYS - 26, top.restN)
        assertTrue(f.shown.any { it.part == 1 })
        assertTrue(Patterns.sentence(f.shown.first { it.part == 1 }).startsWith("Wednesday afternoons (12:00–18:00) you walk "))
        assertTrue(f.tested > 0)
        assertEquals(Patterns.DAYS, f.days)
        // nothing else stands out: the other weekdays' afternoons are not listed
        assertTrue(f.shown.all { it.weekday == DayOfWeek.WEDNESDAY || it.part != 1 })
        // no nights, no resting heart rate, no zone or stress minutes: said, not guessed
        assertTrue(f.missing.any { it.startsWith("sleep") })
        assertTrue(f.missing.any { it.startsWith("resting heart rate") })
        assertTrue(f.missing.any { it.startsWith("zone 2+ minutes") })
    }

    @Test fun weekdaysThatLookAlikeShowNoPattern() {
        val hrs = window().map { d -> hours(d, { 400 + 10 * wobble(d) }) }
        val f = Patterns.find(PatIn(today, emptyList(), hours = hrs, zone = zone))
        assertTrue(f.tested > 0)
        assertTrue(f.shown.isEmpty())
    }

    @Test fun tooFewDaysTestsNothing() {
        val hrs = (1..30).map { today.minusDays(it.toLong()) }.map { d -> hours(d, { 400 }) }
        val f = Patterns.find(PatIn(today, emptyList(), hours = hrs, zone = zone))
        assertEquals(0, f.tested) // 4-5 of each weekday, under 8
        assertTrue(f.shown.isEmpty())
    }

    @Test fun sleepIsKeyedToTheEveningItBegan() {
        // Friday nights (ending Saturday morning) are an hour shorter
        val days = window().map { d -> DayRec(d, night = night(d, if (d.dayOfWeek == DayOfWeek.SATURDAY) 380 + wobble(d) else 440 + wobble(d))) }
        val f = Patterns.find(PatIn(today, days, zone = zone))
        val p = f.shown.first { it.num == PatNum.SLEEP }
        assertEquals(DayOfWeek.FRIDAY, p.weekday)
        assertTrue(kotlin.math.abs(p.diff + 60) < 3)
        assertEquals(26, p.n)
        val words = Patterns.sentence(p)
        assertTrue(words, words.startsWith("Friday nights you sleep ") && words.endsWith(" less (26 Friday nights)."))
    }

    @Test fun sentenceAndDetailWords() {
        val p = Pattern(PatNum.STEPS, DayOfWeek.WEDNESDAY, 1, 3100.0, 5000.0, 24, 150, 0.001, -0.9, pass = true, big = true)
        assertEquals("Wednesday afternoons (12:00–18:00) you walk ${Fmt.pct(38)} less (24 Wednesdays).", Patterns.sentence(p))
        val dw = Patterns.detail(p)
        assertTrue(dw, dw.startsWith("On average 3,100 steps against 5,000 steps on 150 other days · a large difference (0.9 of a usual spread)"))
        assertTrue(Patterns.detail(p).endsWith("passed the chance check"))
        val whole = p.copy(part = 3, mean = 5400.0, restMean = 5000.0)
        assertEquals("On Wednesdays you walk ${Fmt.pct(8)} more (24 Wednesdays).", Patterns.sentence(whole))
        val rest = Pattern(PatNum.REST, DayOfWeek.MONDAY, 3, 61.5, 59.0, 20, 140, 0.01, 0.7)
        assertEquals("On Mondays your resting heart rate is 2.5 bpm higher (20 Mondays).", Patterns.sentence(rest))
        assertTrue(Patterns.detail(rest).endsWith("could be chance"))
        val sleep = Pattern(PatNum.SLEEP, DayOfWeek.FRIDAY, 3, 400.0, 430.0, 20, 150, 0.01, -0.6)
        assertEquals("Friday nights you sleep ${Fmt.dur(30)} less (20 Friday nights).", Patterns.sentence(sleep))
        // too little to share: the plain difference
        val zone = Pattern(PatNum.ZONE, DayOfWeek.SUNDAY, 0, 6.0, 2.0, 20, 150, 0.01, 0.6)
        assertEquals("Sunday mornings (06:00–12:00) you spend ${Fmt.dur(4)} more time in zone 2 or above (20 Sundays).", Patterns.sentence(zone))
    }

    @Test fun effectSizeAndBigEnough() {
        assertEquals(-2.0, Patterns.effect(listOf(1.0, 2.0, 3.0), listOf(3.0, 4.0, 5.0)), 1e-9)
        assertEquals(0.0, Patterns.effect(listOf(1.0, 1.0), listOf(1.0, 1.0)), 1e-9)
        assertEquals("a very small difference", Patterns.sizeWords(0.1))
        assertEquals("a small difference", Patterns.sizeWords(-0.3))
        assertEquals("a medium difference", Patterns.sizeWords(0.6))
        assertEquals("a large difference", Patterns.sizeWords(-1.2))
        assertFalse(Patterns.bigEnough(PatNum.STEPS, 150.0, 1000.0))
        assertTrue(Patterns.bigEnough(PatNum.STEPS, -250.0, 2000.0))
        assertFalse(Patterns.bigEnough(PatNum.STEPS, 250.0, 5000.0))
        assertTrue(Patterns.bigEnough(PatNum.SLEEP, -15.0, 420.0))
        assertFalse(Patterns.bigEnough(PatNum.REST, 0.8, 60.0))
        assertTrue(Patterns.bigEnough(PatNum.ZONE, 3.0, 20.0))
    }

    // ------------------------------------------------------------ X19

    private fun year(n: Int): List<LocalDate> = (1..n).map { today.minusDays(it.toLong()) }

    @Test fun recipeIsHiddenUnderTenBestDays() {
        val days = year(90).map { d -> DayRec(d, steps = 5000 + 10 * wobble(d)) }
        val r = Patterns.recipe(PatIn(today, days, zone = zone), BestNum.STEPS)
        assertTrue(r.thin)
        assertEquals(90, r.days)
        assertEquals(9, r.nBest)
        assertTrue(r.rows.isEmpty())
        assertNull(r.cut)
    }

    @Test fun recipeSetsTheTopTenPercentAgainstTheRest() {
        // every tenth day is a big day after a long night; the rest are ordinary
        val days = year(200).mapIndexed { k, d ->
            val best = k % 10 == 0
            DayRec(d, steps = if (best) 15_000 else 6000 + 100 * (k % 7), night = night(d, if (best) 480 + k % 3 else 400 + 5 * (k % 5)), stress = 30 + k % 4)
        }
        val i = PatIn(today, days, tags = mapOf(today.minusDays(3) to "sick"), zone = zone)
        val r = Patterns.recipe(i, BestNum.STEPS)
        assertFalse(r.thin)
        assertEquals(199, r.days) // the tagged day left out
        assertEquals(19, r.nBest)
        assertEquals(15_000.0, r.cut!!, 1e-9)
        val sleep = r.rows.first { it.id == "sleep" }
        assertEquals(19, sleep.nBest)
        assertEquals(180, sleep.nRest)
        assertTrue(sleep.best!! >= 480.0)
        assertTrue(sleep.rest!! <= 420.0)
        assertTrue(sleep.pass)
        assertTrue(Patterns.rowWords(sleep).startsWith("Best days: 8 h"))
        val weekend = r.rows.first { it.id == "weekend" }
        assertEquals(FeatKind.SHARE, weekend.kind)
        assertEquals(weekend.hitsBest.toDouble() / weekend.nBest, weekend.best!!, 1e-9)
        assertTrue(r.left.any { it.startsWith("Place: ") }) // no office / home days known
        assertTrue(r.rows.none { it.id == "office" })
        // readiness leaves sleep out: it is part of readiness itself
        val scores = days.associate { it.date to mapOf("readiness" to (it.steps!! / 200.0)) }
        val rr = Patterns.recipe(PatIn(today, days, scores = scores, zone = zone), BestNum.READINESS)
        assertTrue(rr.rows.none { it.id == "sleep" })
        assertTrue(rr.left.any { it.startsWith("Sleep the night before: left out") })
        assertEquals(BestNum.READINESS, Patterns.bestDefault(PatternsUi(recipes = listOf(rr))))
        assertEquals(BestNum.STEPS, Patterns.bestDefault(PatternsUi()))
    }

    @Test fun lowerIsBetterForRestingHeartRate() {
        val days = year(120).mapIndexed { k, d -> DayRec(d, rest = if (k % 10 == 0) 52.0 else 60.0 + k % 3) }
        val r = Patterns.recipe(PatIn(today, days, zone = zone), BestNum.REST)
        assertEquals(12, r.nBest)
        assertEquals(52.0, r.cut!!, 1e-9)
        assertEquals("52 bpm", Patterns.bestWords(BestNum.REST, 52.0))
    }

    @Test fun guardWords() {
        assertEquals("Too few days to test", Patterns.guardWords(null, false))
        assertTrue(Patterns.guardWords(0.001, true).startsWith("Passed the chance check ("))
        assertTrue(Patterns.guardWords(0.4, false).startsWith("Could be chance ("))
    }

    // ------------------------------------------------------------ X20

    /** Steps of 8,000 a day for 20 weeks before [today], with [low] days at 4,000 and [none] days with no reading. */
    private fun slumpDays(low: Set<LocalDate>, none: Set<LocalDate> = emptySet()): List<DayRec> =
        (1..140).map { today.minusDays(it.toLong()) }.filter { it !in none }.map { d -> DayRec(d, steps = if (d in low) 4000 else 8000) }

    private fun run(from: Long, to: Long): Set<LocalDate> = (to..from).map { today.minusDays(it) }.toSet()

    @Test fun aRunOfThreeBelowWithASkippedDayInsideAndTheDayItEnded() {
        val low = run(40, 37) - today.minusDays(38)
        val days = slumpDays(low, none = setOf(today.minusDays(38)))
        val s = Patterns.slumps(PatIn(today, days, notes = mapOf(today.minusDays(42) to listOf("late night")), zone = zone), SlumpNum.STEPS)
        assertEquals(1, s.runs.size)
        val r = s.runs.first()
        assertEquals(today.minusDays(40), r.from)
        assertEquals(today.minusDays(37), r.to)
        assertEquals(3, r.below)
        assertEquals(1, r.skipped)
        assertEquals(50.0, r.pct, 1e-9)
        assertFalse(r.open)
        assertEquals(today.minusDays(36), r.end!!.date)
        assertEquals(8000.0, r.end!!.value!!, 1e-9)
        assertEquals(listOf(today.minusDays(43), today.minusDays(42), today.minusDays(41)), r.before.map { it.date })
        assertEquals("late night", r.before[1].note)
        // the counts: a note in the 3 days before 1 of 1 run
        val note = s.counts.first { it.id == "note" }
        assertEquals(1, note.runs)
        assertEquals(1, note.of)
        assertNull(note.p) // one run: too few to test
        assertTrue(s.checked > 0)
        assertTrue(s.skipped > 0) // the year before the first days, and the day with no reading
    }

    @Test fun twoBelowIsNotARunAndARunCanStillBeGoing() {
        val days = slumpDays(run(50, 49) + run(3, 1))
        val s = Patterns.slumps(PatIn(today, days, zone = zone), SlumpNum.STEPS)
        assertEquals(1, s.runs.size)
        val r = s.runs.first()
        assertTrue(r.open)
        assertNull(r.end)
        assertEquals(today.minusDays(3), r.from)
        assertEquals(today.minusDays(1), r.to)
    }

    @Test fun threeDaysWithNoReadingEndARun() {
        val days = slumpDays(run(60, 58), none = run(57, 55))
        val s = Patterns.slumps(PatIn(today, days, zone = zone), SlumpNum.STEPS)
        assertEquals(1, s.runs.size)
        val r = s.runs.first()
        assertFalse(r.open)
        assertNull(r.end)
        assertEquals(0, r.skipped)
        assertEquals(3, r.below)
    }

    @Test fun manyRunsAreCountedAgainstYourOtherDays() {
        // a slump every 3 weeks, each after a tagged travel day
        val starts = (0 until 9).map { 30L + 11 * it }
        val low = starts.flatMap { run(it, it - 2) }.toSet()
        val tags = starts.associate { today.minusDays(it + 1) to "travel" }
        val s = Patterns.slumps(PatIn(today, slumpDays(low), tags = tags, zone = zone), SlumpNum.STEPS)
        assertEquals(9, s.runs.size)
        assertEquals(s.runs.sortedByDescending { it.from }, s.runs) // newest first
        val tag = s.counts.first { it.id == "tag" }
        assertEquals(9, tag.runs)
        assertEquals(9, tag.of)
        assertNotNull(tag.p) // round 5 C-101: tested from 8 runs, by Fisher's exact test
        assertTrue(tag.pass)
        assertTrue(tag.base!! < 0.3)
        assertTrue(Patterns.countWords(tag).startsWith("9 of 9 runs (${Fmt.pct(100)}), against "))
        // 5 runs of the same: counts only, never tested (3-7 all-same runs are common by chance)
        val five = Patterns.slumps(PatIn(today, slumpDays(starts.take(5).flatMap { run(it, it - 2) }.toSet()), tags = tags, zone = zone), SlumpNum.STEPS)
        assertTrue(five.counts.all { it.p == null && !it.pass })
        val line = Patterns.dayLine(SlumpNum.STEPS, s.runs.first().before.last(), today)
        assertTrue(line, line.contains("8,000 steps (usual 8,000 steps)") && line.endsWith("tagged travel"))
    }

    // ------------------------------------------------------------ X21

    @Test fun seasonsNeedMoreThanAYear() {
        val days = (1..300).map { today.minusDays(it.toLong()) }.map { DayRec(it, steps = 6000) }
        val s = Patterns.seasons(PatIn(today, days, zone = zone), SeasonNum.STEPS)
        assertFalse(s.enough)
        assertEquals(300, s.span)
        assertEquals(300, s.days)
        assertTrue(s.months.isEmpty())
    }

    @Test fun aMonthThatStandsOutAndTaggedDays() {
        // two years: Julys 3,000 steps a day more; 10 festival days far over
        val all = (1..730).map { today.minusDays(it.toLong()) }
        val fest = all.filter { it.monthValue == 3 && it.dayOfMonth in 10..14 }.toSet()
        val days = all.mapIndexed { k, d -> DayRec(d, steps = if (d in fest) 12_000 else 6000 + 100 * (k % 7) + if (d.monthValue == 7) 3000 else 0) }
        val tags = fest.associateWith { "festival" }
        val s = Patterns.seasons(PatIn(today, days, tags = tags, zone = zone), SeasonNum.STEPS)
        assertTrue(s.enough)
        assertEquals(12, s.months.size)
        val july = s.months.first { it.month == 7 }
        assertEquals(62, july.n)
        assertEquals(2, july.years)
        assertTrue(july.pass && july.big)
        assertTrue(Patterns.monthSentence(SeasonNum.STEPS, july).startsWith("In July you walk "))
        assertTrue(Patterns.monthSentence(SeasonNum.STEPS, july).endsWith(" more than the rest of the year (62 days over 2 years)."))
        assertTrue(s.months.filter { it.month != 7 }.none { it.pass && it.big })
        val march = s.months.first { it.month == 3 }
        assertEquals(62 - 10, march.n) // the festival days are left out of the months
        val f = s.tags.single()
        assertEquals(DayTag.FESTIVAL, f.tag)
        assertEquals(10, f.n)
        assertTrue(f.pass && f.big)
        assertTrue(Patterns.tagSentence(SeasonNum.STEPS, f).startsWith("On days you tagged festival you walk "))
        // no holiday calendar read: no holiday row
        assertNull(s.holiday)
    }

    // ------------------------------------------------------------ X21 holidays (5.2 B7)

    @Test fun holidayCalendarsAreGooglesOrNamedForHolidays() {
        assertTrue(HolidayCal.isHoliday("Holidays in India", "en.indian#holiday@group.v.calendar.google.com", "user@example.com"))
        assertTrue(HolidayCal.isHoliday("Feiertage", "de.german#holiday@group.v.calendar.google.com", null))
        assertTrue(HolidayCal.isHoliday("Public Holidays", "phone", "Local"))
        assertTrue(HolidayCal.isHoliday("Holiday", null, null))
        assertFalse(HolidayCal.isHoliday("user@example.com", "user@example.com", "user@example.com"))
        assertFalse(HolidayCal.isHoliday("Birthdays", "addressbook#contacts@group.v.calendar.google.com", null))
        assertFalse(HolidayCal.isHoliday("Holidaymakers club", null, null))
        assertFalse(HolidayCal.isHoliday(null, null, null))
    }

    @Test fun holidayDaysKeepPublicOnesInTheRange() {
        fun utc(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val d1 = LocalDate.of(2025, 10, 20)
        val evs = listOf(
            HolidayCal.Ev(utc(d1), utc(d1.plusDays(1)), true, "Public holiday"),
            // two days long, the second outside the range
            HolidayCal.Ev(utc(LocalDate.of(2026, 5, 31)), utc(LocalDate.of(2026, 6, 2)), true, null),
            HolidayCal.Ev(utc(LocalDate.of(2025, 11, 1)), utc(LocalDate.of(2025, 11, 2)), true, "Observance\nTo hide observances, go to Google Calendar Settings"),
            HolidayCal.Ev(utc(LocalDate.of(2025, 11, 5)), utc(LocalDate.of(2025, 11, 6)), true, "Restricted holiday"),
            // a timed event: its start date in the phone's zone (05:30 ahead of UTC: 20:00 UTC = the next day)
            HolidayCal.Ev(utc(LocalDate.of(2025, 12, 24)) + 20 * 3600_000L, utc(LocalDate.of(2025, 12, 24)) + 22 * 3600_000L, false, "Gazetted holiday"),
            HolidayCal.Ev(utc(LocalDate.of(2020, 1, 1)), utc(LocalDate.of(2020, 1, 2)), true, "Public holiday"),
        )
        val got = HolidayCal.days(evs, LocalDate.of(2024, 6, 1), LocalDate.of(2026, 5, 31), java.time.ZoneId.of("Asia/Kolkata"))
        assertEquals(listOf(d1, LocalDate.of(2025, 12, 25), LocalDate.of(2026, 5, 31)), got.toList())
        assertTrue(HolidayCal.kept("Public holiday") && HolidayCal.kept(null) && !HolidayCal.kept("Observance"))
    }

    @Test fun publicHolidaysAgainstYourOtherDays() {
        // two years kept; the calendar holds one year back: 14 holidays far over, one of them tagged sick (left out)
        val all = (1..730).map { today.minusDays(it.toLong()) }
        val hol = (1..14).map { today.minusDays(20L * it + 3) }.toSet()
        val sick = hol.first()
        val days = all.mapIndexed { k, d -> DayRec(d, steps = if (d in hol) 11_000 else 6000 + 100 * (k % 7)) }
        val read = Holidays(HolState.READ, hol, listOf("Holidays in India"))
        val s = Patterns.seasons(PatIn(today, days, tags = mapOf(sick to "sick"), zone = zone, holidays = read), SeasonNum.STEPS)
        val r = s.holiday!!
        assertEquals(13, r.n)
        assertEquals(hol.min(), r.from)
        // the other days only from the first holiday on, untagged, not holidays
        val others = all.count { !it.isBefore(hol.min()) && it !in hol }
        assertEquals(others, r.restN)
        assertEquals(11_000.0, r.median!!, 0.0)
        assertTrue(r.pass && r.big)
        assertTrue(Patterns.holidaySentence(SeasonNum.STEPS, r), Patterns.holidaySentence(SeasonNum.STEPS, r).startsWith("On public holidays you walk "))
        assertTrue(Patterns.holidaySentence(SeasonNum.STEPS, r).endsWith(" than on your other days (13 holidays)."))
        // calendar access off, or no holiday calendar: no row; the whole answer carries the state for the screen
        assertNull(Patterns.seasons(PatIn(today, days, zone = zone, holidays = Holidays(HolState.NONE)), SeasonNum.STEPS).holiday)
        val u = Patterns.all(PatIn(today, days, tags = mapOf(sick to "sick"), zone = zone, holidays = read))
        assertEquals(HolState.READ, u.holidays.state)
        assertEquals(13, u.seasons.first { it.num == SeasonNum.STEPS }.holiday!!.n)
        // too few holidays for the test: shown with its days, no chance check
        val few = Holidays(HolState.READ, hol.take(3).toSet(), listOf("Holidays in India"))
        val f = Patterns.seasons(PatIn(today, days, tags = mapOf(sick to "sick"), zone = zone, holidays = few), SeasonNum.STEPS).holiday!!
        assertNull(f.p)
        assertFalse(f.pass)
    }

    // ------------------------------------------------------------ all of it

    @Test fun allOnNoDaysDrawsHonestEmptyStates() {
        val u = Patterns.all(PatIn(today, emptyList(), zone = zone))
        assertTrue(u.ready)
        assertEquals(0, u.found!!.tested)
        assertEquals(HourNum.entries.size, u.maps.size)
        assertTrue(u.maps.all { it.shown == 0 })
        assertTrue(u.recipes.all { it.thin })
        assertTrue(u.slumps.all { it.runs.isEmpty() && it.checked == 0 })
        assertTrue(u.seasons.all { !it.enough && it.span == 0 })
        assertEquals(BestNum.STEPS, Patterns.bestDefault(u))
    }

    @Test fun privacyAndRegisteredStarts() {
        assertTrue(PatternsText.PRIVACY.contains("leaves the phone"))
        assertEquals(setOf(PatternsText.CARD), PatternsText.CARDS.keys)
        assertEquals(PatternsText.CARDS.keys, PatternsText.NO_SUM.keys)
        assertEquals(5, PatternsText.FEATURES.size)
    }
}
